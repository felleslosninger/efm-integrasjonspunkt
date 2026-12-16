package no.difi.meldingsutveksling.nextmove;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.NextMoveQueue;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.fiks.svarinn.SvarInnPackage;
import no.difi.meldingsutveksling.ks.svarinn.Forsendelse;
import no.difi.meldingsutveksling.ks.svarinn.SvarInnService;
import no.difi.move.common.io.pipe.PromiseMaker;
import no.difi.move.common.io.pipe.PromiseRuntimeException;
import no.difi.move.common.io.pipe.Reject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.Resource;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SvarInnNextMoveForwarderTest {

    @Mock
    private SvarInnNextMoveConverter converter;
    @Mock
    private SvarInnService svarInnService;
    @Mock
    private NextMoveQueue nextMoveQueue;
    @Mock
    private ObjectProvider<TransactionTemplate> transactionTemplateProvider;

    private SvarInnNextMoveForwarder target;
    private final Forsendelse forsendelse = new Forsendelse().setId("forsendelse-id");

    @BeforeEach
    void setUp() {
        target = new SvarInnNextMoveForwarder(converter, svarInnService, nextMoveQueue,
            new PromiseMaker(new SyncTaskExecutor(), transactionTemplateProvider));
    }

    @Test
    void accept_ConvertedForsendelse_IsQueuedAndConfirmed() {
        StandardBusinessDocument sbd = mock(StandardBusinessDocument.class);
        Resource asic = mock(Resource.class);
        when(converter.convert(eq(forsendelse), any())).thenReturn(new SvarInnPackage(sbd, asic, () -> {
        }));

        target.accept(forsendelse);

        verify(nextMoveQueue).enqueueIncomingMessage(sbd, ServiceIdentifier.DPF, asic);
        verify(svarInnService).confirmMessage(forsendelse);
        verify(svarInnService, never()).setPermanentErrorStateForMessage(any(), any());
    }

    @Test
    void accept_UnprocessableForsendelse_IsReportedToFiksAsFailed() {
        when(converter.convert(eq(forsendelse), any()))
            .thenThrow(new UnprocessableForsendelseException(
                "Invalid forsendelse: metadataFraAvleverendeSystem.journalaar is not a whole number: 'abc'",
                new NumberFormatException("For input string: \"abc\"")));

        assertDoesNotThrow(() -> target.accept(forsendelse));

        verify(svarInnService).setPermanentErrorStateForMessage(forsendelse,
            "Invalid forsendelse: metadataFraAvleverendeSystem.journalaar is not a whole number: 'abc'");
        verify(svarInnService, never()).confirmMessage(any());
        verifyNoInteractions(nextMoveQueue);
    }

    /**
     * Reads the log event from Logback rather than capturing System.out: System.out is shared by the whole JVM, and test
     * classes run concurrently, so another test restoring it could make this test miss the line.
     */
    @Test
    void accept_UnprocessableForsendelse_RawValueCannotAddLinesToTheLog() {
        when(converter.convert(eq(forsendelse), any()))
            .thenThrow(new UnprocessableForsendelseException(
                "Invalid forsendelse: metadataFraAvleverendeSystem.journalaar is not a whole number: 'abc\nFORGED'",
                new NumberFormatException("For input string: \"abc\nFORGED\"")));
        Logger logger = (Logger) LoggerFactory.getLogger(SvarInnNextMoveForwarder.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            target.accept(forsendelse);
        } finally {
            logger.detachAppender(appender);
        }

        String thread = Thread.currentThread().getName();
        List<ILoggingEvent> events = appender.list.stream()
            .filter(event -> thread.equals(event.getThreadName()))
            .toList();
        assertEquals(1, events.size(), events::toString);
        ILoggingEvent event = events.getFirst();
        assertEquals(Level.ERROR, event.getLevel());
        assertTrue(event.getFormattedMessage().contains("is not a whole number: 'abc FORGED'"), event.getFormattedMessage());
        assertFalse(event.getFormattedMessage().contains("\n"), event.getFormattedMessage());
        // A logged exception would put the raw value in the log through its message and cause
        assertNull(event.getThrowableProxy());
    }

    @Test
    void accept_ReportingToFiksFails_ThrowsSoItIsTriedAgainOnNextPoll() {
        when(converter.convert(eq(forsendelse), any()))
            .thenThrow(new UnprocessableForsendelseException(
                "Invalid forsendelse: svarSendesTil.orgnr is not a valid organization number (3 characters)"));
        RuntimeException fiksDown = new IllegalStateException("Fiks unavailable");
        doThrow(fiksDown).when(svarInnService).setPermanentErrorStateForMessage(any(), any());

        var thrown = assertThrows(IllegalStateException.class, () -> target.accept(forsendelse));

        assertSame(fiksDown, thrown);
        verify(svarInnService, never()).confirmMessage(any());
    }

    @Test
    void toFeilmelding_ControlCharactersAreReplacedAndLongMessagesShortened() {
        assertEquals("a b c d e f g", SvarInnNextMoveForwarder.toFeilmelding("a\nb\u0000c\u2028d\u0085e\u009Bf\u009Dg"));

        String feilmelding = SvarInnNextMoveForwarder.toFeilmelding("x".repeat(1000));

        assertEquals(SvarInnNextMoveForwarder.MAX_FEILMELDING_LENGTH, feilmelding.length());
        assertTrue(feilmelding.endsWith("…"));
    }

    @Test
    void toFeilmelding_DoesNotSplitASurrogatePairWhenShortening() {
        // "😀" is two chars, and the pair would be split by cutting after 499 chars
        String feilmelding = SvarInnNextMoveForwarder.toFeilmelding("x".repeat(498) + "😀".repeat(10));

        assertEquals("x".repeat(498) + "…", feilmelding);
    }

    @Test
    void accept_OtherFailure_IsNotReportedToFiksSoItIsRetried() {
        when(converter.convert(eq(forsendelse), any())).thenThrow(new IllegalStateException("download failed"));

        assertThrows(PromiseRuntimeException.class, () -> target.accept(forsendelse));

        verify(svarInnService, never()).setPermanentErrorStateForMessage(any(), any());
        verify(svarInnService, never()).confirmMessage(any());
    }

    @Test
    void accept_PackageIsClosedAfterItIsQueued() {
        StandardBusinessDocument sbd = mock(StandardBusinessDocument.class);
        Resource asic = mock(Resource.class);
        Runnable closeDownload = mock(Runnable.class);
        when(converter.convert(eq(forsendelse), any())).thenReturn(new SvarInnPackage(sbd, asic, closeDownload));

        target.accept(forsendelse);

        var inOrder = inOrder(nextMoveQueue, closeDownload);
        inOrder.verify(nextMoveQueue).enqueueIncomingMessage(sbd, ServiceIdentifier.DPF, asic);
        inOrder.verify(closeDownload).run();
    }

    @Test
    void accept_QueueFailure_PackageIsClosed() {
        // Else the download would hold its connection to SvarInn forever
        Runnable closeDownload = mock(Runnable.class);
        when(converter.convert(eq(forsendelse), any()))
            .thenReturn(new SvarInnPackage(mock(StandardBusinessDocument.class), mock(Resource.class), closeDownload));
        doThrow(new IllegalStateException("database down"))
            .when(nextMoveQueue).enqueueIncomingMessage(any(), any(), any());

        assertThrows(PromiseRuntimeException.class, () -> target.accept(forsendelse));

        verify(closeDownload).run();
    }

    @Test
    void accept_QueueFailure_IsReportedRatherThanTheFailureCausedByClosingThePackage() {
        // Closing the package makes the thread creating the asic fail, and that thread rejects the promise too
        RuntimeException databaseDown = new IllegalStateException("database down");
        when(converter.convert(eq(forsendelse), any())).thenAnswer(invocation -> {
            Reject reject = invocation.getArgument(1);
            return new SvarInnPackage(mock(StandardBusinessDocument.class), mock(Resource.class),
                () -> reject.reject(new IllegalStateException("Could not add manifest to ASiC-E!")));
        });
        doThrow(databaseDown).when(nextMoveQueue).enqueueIncomingMessage(any(), any(), any());

        var thrown = assertThrows(PromiseRuntimeException.class, () -> target.accept(forsendelse));

        assertSame(databaseDown, thrown.getCause());
    }

    @Test
    void accept_QueueFailure_IsNotReportedToFiksSoItIsRetried() {
        when(converter.convert(eq(forsendelse), any()))
            .thenReturn(new SvarInnPackage(mock(StandardBusinessDocument.class), mock(Resource.class), () -> {
            }));
        doThrow(new IllegalStateException("database down"))
            .when(nextMoveQueue).enqueueIncomingMessage(any(), any(), any());

        assertThrows(PromiseRuntimeException.class, () -> target.accept(forsendelse));

        verify(svarInnService, never()).setPermanentErrorStateForMessage(any(), any());
        verify(svarInnService, never()).confirmMessage(any());
    }
}
