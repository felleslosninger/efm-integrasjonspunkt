package no.difi.meldingsutveksling.nextmove;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.google.common.base.Throwables;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.altinnv3.dpo.MessageChannelRepository;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.api.MessagePersister;
import no.difi.meldingsutveksling.api.NextMoveQueue;
import no.difi.meldingsutveksling.domain.sbdh.SBDService;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageInRepository;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.fiks.svarinn.SvarInnPackage;
import no.difi.meldingsutveksling.ks.svarinn.Forsendelse;
import no.difi.meldingsutveksling.ks.svarinn.SvarInnService;
import no.difi.move.common.io.pipe.PipeResource;
import no.difi.move.common.io.pipe.Plumber;
import no.difi.move.common.io.pipe.PromiseMaker;
import no.difi.move.common.io.pipe.PromiseRuntimeException;
import no.difi.move.common.io.pipe.Reject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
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
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class SvarInnNextMoveForwarderTest {

    /**
     * More than a pipe holds (32 KiB), so the thread writing the ASiC waits for a reader
     */
    private static final int MORE_THAN_A_PIPE_HOLDS = 100 * 1024;
    private static final int WHAT_A_PIPE_HOLDS = 32 * 1024;
    /**
     * So much that reading it all would show that the download was not stopped before the ASiC was read to the end
     */
    private static final int LARGE_FORSENDELSE = 64 * 1024 * 1024;
    private static final int CHUNK = 8 * 1024;

    /**
     * Runs the thread creating the ASiC, as SvarInn's threads do
     */
    private final ExecutorService asicExecutor = Executors.newCachedThreadPool();
    private final List<Throwable> rejectedByAsicWriter = new CopyOnWriteArrayList<>();
    private final AtomicLong writtenToTheAsic = new AtomicLong();
    private final AtomicReference<Thread> threadWritingTheAsic = new AtomicReference<>();
    private final AtomicReference<String> threadWritingTheAsicDidNotWait = new AtomicReference<>();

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

    @AfterEach
    void shutDown() {
        asicExecutor.shutdownNow();
    }

    @Test
    void accept_ConvertedForsendelse_IsQueuedAndConfirmed() {
        StandardBusinessDocument sbd = mock(StandardBusinessDocument.class);
        Resource asic = asic();
        when(converter.convert(eq(forsendelse), any())).thenReturn(new SvarInnPackage(sbd, asic, () -> {
        }));

        target.accept(forsendelse);

        verify(nextMoveQueue).enqueueIncomingMessage(eq(sbd), eq(ServiceIdentifier.DPF), isTheAsic(asic));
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
        Resource asic = asic();
        Runnable closeDownload = mock(Runnable.class);
        when(converter.convert(eq(forsendelse), any())).thenReturn(new SvarInnPackage(sbd, asic, closeDownload));

        target.accept(forsendelse);

        var inOrder = inOrder(nextMoveQueue, closeDownload);
        inOrder.verify(nextMoveQueue).enqueueIncomingMessage(eq(sbd), eq(ServiceIdentifier.DPF), isTheAsic(asic));
        inOrder.verify(closeDownload).run();
    }

    @Test
    void accept_QueueFailure_PackageIsClosed() {
        // Else the download would hold its connection to SvarInn forever
        Runnable closeDownload = mock(Runnable.class);
        when(converter.convert(eq(forsendelse), any()))
            .thenReturn(new SvarInnPackage(mock(StandardBusinessDocument.class), asic(), closeDownload));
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
            return new SvarInnPackage(mock(StandardBusinessDocument.class), asic(),
                () -> reject.reject(new IllegalStateException("Could not add manifest to ASiC-E!")));
        });
        doThrow(databaseDown).when(nextMoveQueue).enqueueIncomingMessage(any(), any(), any());

        var thrown = assertThrows(PromiseRuntimeException.class, () -> target.accept(forsendelse));

        assertSame(databaseDown, thrown.getCause());
    }

    @Test
    void accept_QueueFailure_IsNotReportedToFiksSoItIsRetried() {
        when(converter.convert(eq(forsendelse), any()))
            .thenReturn(new SvarInnPackage(mock(StandardBusinessDocument.class), asic(), () -> {
            }));
        doThrow(new IllegalStateException("database down"))
            .when(nextMoveQueue).enqueueIncomingMessage(any(), any(), any());

        assertThrows(PromiseRuntimeException.class, () -> target.accept(forsendelse));

        verify(svarInnService, never()).setPermanentErrorStateForMessage(any(), any());
        verify(svarInnService, never()).confirmMessage(any());
    }

    @Test
    void accept_QueueReadsTheWholeAsic_IsConfirmedAndNothingIsRejected() throws Exception {
        when(converter.convert(eq(forsendelse), any()))
            .thenAnswer(invocation -> streamedPackage(invocation.getArgument(1), MORE_THAN_A_PIPE_HOLDS));
        AtomicLong read = new AtomicLong();
        when(nextMoveQueue.enqueueIncomingMessage(any(), any(), any())).thenAnswer(invocation -> {
            Resource asic = invocation.getArgument(2);
            try (InputStream inputStream = asic.getInputStream()) {
                read.set(inputStream.transferTo(OutputStream.nullOutputStream()));
            }
            return NextMoveQueue.EnqueueResult.ENQUEUED;
        });

        target.accept(forsendelse);

        assertThat(read.get()).isEqualTo(MORE_THAN_A_PIPE_HOLDS);
        assertThreadsCreatingTheAsicHaveFinished();
        assertThat(rejectedByAsicWriter).isEmpty();
        verify(svarInnService).confirmMessage(forsendelse);
    }

    enum QueueFailure {
        /**
         * As when the transaction of enqueueIncomingMessage cannot be started since the database is down, or
         * FileMessagePersister cannot create the file
         */
        BEFORE_THE_ASIC_IS_OPENED,
        /**
         * Not rejected by the forwarder, but the package is still closed
         */
        ERROR_BEFORE_THE_ASIC_IS_OPENED,
        /**
         * As when storing fails after it has read part of the ASiC, and leaves it open
         */
        AFTER_PART_OF_THE_ASIC_IS_READ,
        /**
         * As when DBMessagePersister or FileMessagePersister fails while storing it: they close it
         */
        AFTER_PART_OF_THE_ASIC_IS_READ_AND_IT_IS_CLOSED
    }

    /**
     * The ASiC is written by other threads while it is read, and they wait for a reader when they have written more than
     * the pipe holds. Closing the package stops the download, but not a thread that waits to write, so the ASiC must
     * also be read to the end when the queue fails. Closing it before the end would make the thread writing it reject
     * "Pipe closed" to the caller's promise, so that must not happen before the failure of the queue is rejected.
     */
    @ParameterizedTest
    @EnumSource
    void accept_QueueFailure_ThreadsCreatingTheAsicFinishAndTheQueueFailureIsReported(QueueFailure queueFailure)
        throws Exception {
        Throwable failure = queueFailure == QueueFailure.ERROR_BEFORE_THE_ASIC_IS_OPENED
            ? new StackOverflowError()
            : new CannotCreateTransactionException("Could not open JPA EntityManager for transaction",
            new DataAccessResourceFailureException("Database unavailable"));
        AtomicReference<List<Throwable>> rejectedBeforeTheQueueFailed = new AtomicReference<>();
        when(converter.convert(eq(forsendelse), any()))
            .thenAnswer(invocation -> streamedPackage(invocation.getArgument(1), LARGE_FORSENDELSE));
        when(nextMoveQueue.enqueueIncomingMessage(any(), any(), any())).thenAnswer(invocation -> {
            Resource asic = invocation.getArgument(2);
            switch (queueFailure) {
                case AFTER_PART_OF_THE_ASIC_IS_READ -> {
                    asic.getInputStream().readNBytes(CHUNK);
                    waitUntilTheThreadWritingTheAsicWaitsForAReader(WHAT_A_PIPE_HOLDS + CHUNK);
                }
                case AFTER_PART_OF_THE_ASIC_IS_READ_AND_IT_IS_CLOSED -> {
                    try (InputStream inputStream = asic.getInputStream()) {
                        inputStream.readNBytes(CHUNK);
                        waitUntilTheThreadWritingTheAsicWaitsForAReader(WHAT_A_PIPE_HOLDS + CHUNK);
                    }
                    // Had closing it closed the pipe, the thread writing it would fail at once
                    waitBrieflyFor(() -> !rejectedByAsicWriter.isEmpty());
                }
                default -> waitUntilTheThreadWritingTheAsicWaitsForAReader(WHAT_A_PIPE_HOLDS);
            }
            rejectedBeforeTheQueueFailed.set(List.copyOf(rejectedByAsicWriter));
            throw failure;
        });

        var thrown = assertThrows(PromiseRuntimeException.class, () -> target.accept(forsendelse));

        assertThat(threadWritingTheAsicDidNotWait.get()).isNull();
        // The promise reports the first failure rejected
        assertThat(rejectedBeforeTheQueueFailed.get()).isEmpty();
        if (failure instanceof RuntimeException) {
            assertSame(failure, thrown.getCause());
        } else {
            assertThat(Throwables.getCausalChain(thrown)).contains(failure);
        }
        assertThreadsCreatingTheAsicHaveFinished();
        // The download is stopped before the ASiC is read to the end, so the rest of the forsendelse is not downloaded
        assertThat(writtenToTheAsic.get()).isLessThan(LARGE_FORSENDELSE);
        verify(svarInnService, never()).confirmMessage(any());
        verify(svarInnService, never()).setPermanentErrorStateForMessage(any(), any());
    }

    /**
     * With the real queue, failing as when the database is down when it looks for a duplicate. The queue leaves the
     * ASiC to the package, which stops the download before it reads the ASiC to the end.
     */
    @Test
    void accept_RealQueueFailsBeforeTheAsicIsWritten_DownloadIsStoppedBeforeTheAsicIsReadToTheEnd() throws Exception {
        NextMoveMessageInRepository messageRepo = mock(NextMoveMessageInRepository.class);
        target = new SvarInnNextMoveForwarder(converter, svarInnService,
            new NextMoveQueueImpl(messageRepo, mock(ConversationService.class), mock(SBDService.class),
                mock(MessagePersister.class), mock(TimeToLiveHelper.class), mock(ResponseStatusSender.class),
                mock(MessageChannelRepository.class)),
            new PromiseMaker(new SyncTaskExecutor(), transactionTemplateProvider));
        StandardBusinessDocument sbd = mock(StandardBusinessDocument.class);
        when(sbd.getMessageId()).thenReturn("message-id");
        when(sbd.getType()).thenReturn("arkivmelding");
        when(sbd.getAny()).thenReturn(new ArkivmeldingMessage());
        RuntimeException failure = new DataAccessResourceFailureException("Database unavailable");
        when(converter.convert(eq(forsendelse), any()))
            .thenAnswer(invocation -> streamedPackage(invocation.getArgument(1), LARGE_FORSENDELSE, sbd));
        when(messageRepo.findByMessageId("message-id")).thenAnswer(invocation -> {
            waitUntilTheThreadWritingTheAsicWaitsForAReader(WHAT_A_PIPE_HOLDS);
            throw failure;
        });

        var thrown = assertThrows(PromiseRuntimeException.class, () -> target.accept(forsendelse));

        assertThat(threadWritingTheAsicDidNotWait.get()).isNull();
        assertSame(failure, thrown.getCause());
        assertThreadsCreatingTheAsicHaveFinished();
        assertThat(writtenToTheAsic.get()).isLessThan(LARGE_FORSENDELSE);
        verify(svarInnService, never()).confirmMessage(any());
    }

    private SvarInnPackage streamedPackage(Reject reject, int size) {
        return streamedPackage(reject, size, mock(StandardBusinessDocument.class));
    }

    /**
     * Like the encrypted ASiC from SvarInnNextMoveConverter: written by another thread while the forsendelse is
     * downloaded, and that thread rejects its failures to the caller's promise. Closing the package closes the download,
     * and the thread then fails the next time it would read from it.
     */
    private SvarInnPackage streamedPackage(Reject reject, int size, StandardBusinessDocument sbd) {
        AtomicBoolean downloadClosed = new AtomicBoolean();
        Reject recordingReject = t -> {
            rejectedByAsicWriter.add(t);
            reject.reject(t);
        };
        Plumber plumber = new Plumber(new TaskExecutorAdapter(asicExecutor));
        var asic = plumber.pipe("Creating and encrypting ASiC-E", inlet -> {
            threadWritingTheAsic.set(Thread.currentThread());
            try {
                byte[] chunk = new byte[CHUNK];
                while (writtenToTheAsic.get() < size) {
                    if (downloadClosed.get()) {
                        throw new IOException("Pipe closed (reading the download)");
                    }
                    int length = (int) Math.min(chunk.length, size - writtenToTheAsic.get());
                    inlet.write(chunk, 0, length);
                    writtenToTheAsic.addAndGet(length);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, recordingReject);
        return new SvarInnPackage(sbd, new PipeResource(asic, "Encrypted ASiC-E"), () -> downloadClosed.set(true));
    }

    private static Resource asic() {
        return new ByteArrayResource(new byte[0], "Encrypted ASiC-E");
    }

    /**
     * The queue gets the asic from the package, which closes it with the package
     */
    private static Resource isTheAsic(Resource asic) {
        return argThat(resource -> resource.getDescription().equals(asic.getDescription()));
    }

    private void assertThreadsCreatingTheAsicHaveFinished() throws InterruptedException {
        asicExecutor.shutdown();
        assertThat(asicExecutor.awaitTermination(10, TimeUnit.SECONDS))
            .as("The threads creating the ASiC have finished")
            .isTrue();
    }

    /**
     * Else the queue could fail before the pipe is full, and the thread writing the ASiC would see that the download is
     * closed without waiting for a reader. It only waits in PipedInputStream.awaitSpace, in wait(1000). Not waiting is
     * recorded, not thrown, since the queue's failure would hide it.
     */
    private void waitUntilTheThreadWritingTheAsicWaitsForAReader(long written) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (writtenToTheAsic.get() < written
            || threadWritingTheAsic.get() == null
            || threadWritingTheAsic.get().getState() != Thread.State.TIMED_WAITING) {
            if (System.nanoTime() > deadline) {
                threadWritingTheAsicDidNotWait.set("The thread writing the ASiC does not wait for a reader after"
                    + " writing %d bytes, but %d".formatted(written, writtenToTheAsic.get()));
                return;
            }
            Thread.sleep(10);
        }
    }

    /**
     * Gives something that may happen time to happen, without failing if it does not
     */
    private static void waitBrieflyFor(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
    }
}
