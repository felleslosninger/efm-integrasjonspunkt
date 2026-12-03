package no.difi.meldingsutveksling.status.strategy;

import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.api.NextMoveQueue;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.ks.svarut.ForsendelseStatus;
import no.difi.meldingsutveksling.ks.svarut.SvarUtService;
import no.difi.meldingsutveksling.ks.svarut.SvarUtServiceException;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.sbd.SBDFactory;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.meldingsutveksling.status.MessageStatus;
import no.difi.meldingsutveksling.status.MessageStatusFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatcher;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

import java.lang.reflect.UndeclaredThrowableException;
import java.time.Clock;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * En avsender som SvarUt-kallene feiler for (f.eks. uten oppsett under difi.move.fiks.ut.rest.paa-vegne-av) skal
 * ikke stoppe statusoppdateringen for de andre meldingene.
 */
@ExtendWith(MockitoExtension.class)
class DpfStatusStrategyTest {

    private static final String SENDER = "910075918";
    private static final String OTHER_SENDER = "991825827";

    @Mock private SBDFactory sbdFactory;
    @Mock private NextMoveQueue nextMoveQueue;
    @Mock private SvarUtService svarUtService;
    @Mock private ConversationService conversationService;

    private final MessageStatusFactory messageStatusFactory = new MessageStatusFactory(Clock.systemUTC());
    private DpfStatusStrategy strategy;

    @BeforeEach
    void setUp() {
        IntegrasjonspunktProperties properties = new IntegrasjonspunktProperties();
        properties.setArkivmelding(new IntegrasjonspunktProperties.Arkivmelding().setDefaultDocumentType("annen-dokumenttype"));
        strategy = new DpfStatusStrategy(sbdFactory, nextMoveQueue, svarUtService, conversationService, messageStatusFactory, properties);
    }

    // Begge rekkefølger, siden avsenderne behandles i rekkefølgen til et HashMap
    @ParameterizedTest
    @CsvSource({SENDER + "," + OTHER_SENDER, OTHER_SENDER + "," + SENDER})
    void failingStatusLookupForOneSender_doesNotStopTheOtherSenders(String okSender, String failingSender) {
        Conversation ok = conversation("message-1", okSender);
        Conversation failing = conversation("message-2", failingSender);
        given(svarUtService.getForsendelseId(ok)).willReturn("forsendelse-1");
        given(svarUtService.getForsendelseId(failing)).willReturn("forsendelse-2");
        given(svarUtService.getForsendelseStatuser(okSender, Set.of("forsendelse-1")))
            .willReturn(List.of(new ForsendelseStatus("forsendelse-1", lest())));
        given(svarUtService.getForsendelseStatuser(failingSender, Set.of("forsendelse-2")))
            .willThrow(new RuntimeException("Status 403"));

        strategy.updateStatuses(new LinkedHashSet<>(List.of(failing, ok)));

        verify(conversationService).registerStatus(eq(ok), argThat(isStatus(ReceiptStatus.LEST)));
        verify(conversationService, never()).registerStatus(eq(failing), any(MessageStatus.class));
    }

    @Test
    void failingForsendelseIdLookup_doesNotStopTheOtherMessages_andDoesNotSetFeil() {
        Conversation ok = conversation("message-1", SENDER);
        Conversation failing = conversation("message-2", OTHER_SENDER);
        given(svarUtService.getForsendelseId(failing))
            .willThrow(new SvarUtServiceException("No SvarUt account for sender " + OTHER_SENDER));
        given(svarUtService.getForsendelseId(ok)).willReturn("forsendelse-1");
        given(svarUtService.getForsendelseStatuser(SENDER, Set.of("forsendelse-1")))
            .willReturn(List.of(new ForsendelseStatus("forsendelse-1", lest())));

        strategy.updateStatuses(new LinkedHashSet<>(List.of(failing, ok)));

        verify(conversationService).registerStatus(eq(ok), argThat(isStatus(ReceiptStatus.LEST)));
        verify(conversationService, never()).registerStatus(eq(failing), any(MessageStatus.class));
    }

    @Test
    void otherSvarUtFailureInForsendelseIdLookup_doesNotStopTheOtherMessages() {
        Conversation ok = conversation("message-1", SENDER);
        Conversation failing = conversation("message-2", OTHER_SENDER);
        // F.eks. SvarUtKlientException, feil fra Maskinporten eller tidsavbrudd i Jetty
        given(svarUtService.getForsendelseId(failing)).willThrow(new RuntimeException("Status 403"));
        given(svarUtService.getForsendelseId(ok)).willReturn("forsendelse-1");
        given(svarUtService.getForsendelseStatuser(SENDER, Set.of("forsendelse-1")))
            .willReturn(List.of(new ForsendelseStatus("forsendelse-1", lest())));

        strategy.updateStatuses(new LinkedHashSet<>(List.of(failing, ok)));

        verify(conversationService).registerStatus(eq(ok), argThat(isStatus(ReceiptStatus.LEST)));
        verify(conversationService, never()).registerStatus(eq(failing), any(MessageStatus.class));
    }

    @Test
    void databaseFailure_isNotSwallowed() {
        Conversation conversation = conversation("message-1", SENDER);
        given(svarUtService.getForsendelseId(conversation)).willThrow(new DataAccessResourceFailureException("database"));

        assertThatExceptionOfType(DataAccessResourceFailureException.class)
            .isThrownBy(() -> strategy.updateStatuses(Set.of(conversation)));
    }

    @Test
    void wrappedInterruptInStatusLookup_stopsThePoll_andRestoresTheInterruptFlag() {
        Conversation conversation = conversation("message-1", SENDER);
        given(svarUtService.getForsendelseId(conversation)).willReturn("forsendelse-1");
        // Slik CGLIB-proxyen til SvarUtService pakker inn Jetty sitt InterruptedException
        given(svarUtService.getForsendelseStatuser(SENDER, Set.of("forsendelse-1")))
            .willThrow(new UndeclaredThrowableException(new InterruptedException()));

        try {
            assertThatExceptionOfType(UndeclaredThrowableException.class)
                .isThrownBy(() -> strategy.updateStatuses(Set.of(conversation)));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void otherFailureInForsendelseIdLookup_doesNotSkipTheSendersOtherMessages() {
        Conversation failing = conversation("message-1", SENDER);
        Conversation ok = conversation("message-2", SENDER);
        // F.eks. 404 for eksternRef til én melding
        given(svarUtService.getForsendelseId(failing)).willThrow(new RuntimeException("Status 404"));
        given(svarUtService.getForsendelseId(ok)).willReturn("forsendelse-2");
        given(svarUtService.getForsendelseStatuser(SENDER, Set.of("forsendelse-2")))
            .willReturn(List.of(new ForsendelseStatus("forsendelse-2", lest())));

        strategy.updateStatuses(new LinkedHashSet<>(List.of(failing, ok)));

        verify(conversationService).registerStatus(eq(ok), argThat(isStatus(ReceiptStatus.LEST)));
    }

    @Test
    void wrappedInterruptInForsendelseIdLookup_stopsThePoll() {
        Conversation interrupted = conversation("message-1", SENDER);
        Conversation next = conversation("message-2", OTHER_SENDER);
        // getForsendelseId er @Cacheable, så proxyen pakker inn Jetty sitt InterruptedException
        given(svarUtService.getForsendelseId(interrupted)).willThrow(new UndeclaredThrowableException(new InterruptedException()));

        try {
            assertThatExceptionOfType(UndeclaredThrowableException.class)
                .isThrownBy(() -> strategy.updateStatuses(new LinkedHashSet<>(List.of(interrupted, next))));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verify(svarUtService, never()).getForsendelseId(next);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void rawInterruptInStatusLookup_stopsThePoll() {
        Conversation conversation = conversation("message-1", SENDER);
        given(svarUtService.getForsendelseId(conversation)).willReturn("forsendelse-1");
        // fiks-svarut-klient kaster Jetty sitt InterruptedException uten å deklarere det
        given(svarUtService.getForsendelseStatuser(SENDER, Set.of("forsendelse-1"))).willAnswer(i -> {
            throw new InterruptedException();
        });

        try {
            assertThatExceptionOfType(InterruptedException.class)
                .isThrownBy(() -> strategy.updateStatuses(Set.of(conversation)));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void transactionFailure_isNotSwallowed() {
        Conversation conversation = conversation("message-1", SENDER);
        given(svarUtService.getForsendelseId(conversation)).willThrow(new CannotCreateTransactionException("transaction"));

        assertThatExceptionOfType(CannotCreateTransactionException.class)
            .isThrownBy(() -> strategy.updateStatuses(Set.of(conversation)));
    }

    @Test
    void senderWithoutConfiguration_isLookedUpOncePerPoll() {
        Conversation first = conversation("message-1", OTHER_SENDER);
        Conversation second = conversation("message-2", OTHER_SENDER);
        given(svarUtService.getForsendelseId(first))
            .willThrow(new SvarUtServiceException("No SvarUt account for sender " + OTHER_SENDER));

        strategy.updateStatuses(new LinkedHashSet<>(List.of(first, second)));

        verify(svarUtService, never()).getForsendelseId(second);
        verify(conversationService, never()).registerStatus(any(Conversation.class), any(MessageStatus.class));
    }

    @Test
    void databaseFailureInStatusLookup_isNotSwallowed() {
        Conversation conversation = conversation("message-1", SENDER);
        given(svarUtService.getForsendelseId(conversation)).willReturn("forsendelse-1");
        given(svarUtService.getForsendelseStatuser(SENDER, Set.of("forsendelse-1")))
            .willThrow(new DataAccessResourceFailureException("database"));

        assertThatExceptionOfType(DataAccessResourceFailureException.class)
            .isThrownBy(() -> strategy.updateStatuses(Set.of(conversation)));
    }

    private MessageStatus lest() {
        return messageStatusFactory.getMessageStatus(ReceiptStatus.LEST);
    }

    private static ArgumentMatcher<MessageStatus> isStatus(ReceiptStatus status) {
        return s -> s != null && status.name().equals(s.getStatus());
    }

    private static Conversation conversation(String messageId, String sender) {
        Conversation conversation = new Conversation()
            .setMessageId(messageId)
            .setSenderIdentifier(sender)
            .setDocumentIdentifier("dokumenttype")
            .setPollable(true);
        conversation.setMessageStatuses(new HashSet<>());
        return conversation;
    }
}
