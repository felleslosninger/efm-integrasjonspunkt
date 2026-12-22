package no.difi.meldingsutveksling.nextmove.v2;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.api.MessagePersister;
import no.difi.meldingsutveksling.nextmove.ConversationDirection;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.meldingsutveksling.status.ConversationRepository;
import no.difi.meldingsutveksling.status.MessageStatus;
import no.difi.meldingsutveksling.status.MessageStatusFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// The log appender is on a shared logger, and a Spring context starting in another test class resets Logback and
// removes it: so no other test class may run at the same time
@Isolated
@ExtendWith(MockitoExtension.class)
class TimeToLiveExpiredHandlerTest {

    private static final long ID = 1L;
    private static final String MESSAGE_ID = "0d1f2ac9-20b9-4d74-a35a-93a5a5903c7d";
    private static final OffsetDateTime EXPIRY = OffsetDateTime.of(2026, 12, 17, 16, 20, 25, 0, ZoneOffset.UTC);

    @Mock
    private ConversationService conversationService;
    @Mock
    private ConversationRepository repo;
    @Mock
    private MessageStatusFactory messageStatusFactory;
    @Mock
    private NextMoveMessageInRepository inRepository;
    @Mock
    private BusinessMessageFileRepository businessMessageFileRepository;
    @Mock
    private MessagePersister messagePersister;

    private Logger logger;
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    private TimeToLiveExpiredHandler handler;

    @BeforeEach
    void setUp() {
        handler = new TimeToLiveExpiredHandler(conversationService, repo, messageStatusFactory, inRepository,
                businessMessageFileRepository, messagePersister);
        // Not in a field initializer: with tests in parallel, SLF4J may not be initialized yet and give a SubstituteLogger
        logger = (Logger) LoggerFactory.getLogger(TimeToLiveExpiredHandler.class);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
    }

    @Test
    void outgoingMessageThatWasNeverSentIsLoggedAsWarn() {
        Conversation conversation = conversation(ConversationDirection.OUTGOING, ReceiptStatus.OPPRETTET);
        expire(conversation);

        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                    .startsWith("Message [id=%s, serviceIdentifier=DPV] expired at %s without having been sent."
                            .formatted(MESSAGE_ID, EXPIRY))
                    .contains("POST /api/messages/out/{messageId}");
            assertThat(event.getMarkerList()).singleElement().asString().contains(MESSAGE_ID);
        });
        verify(conversationService).registerStatus(any(Conversation.class), any(MessageStatus.class));
    }

    @Test
    void outgoingMessageThatWasSentIsNotLogged() {
        expire(conversation(ConversationDirection.OUTGOING, ReceiptStatus.OPPRETTET, ReceiptStatus.SENDT));

        assertThat(appender.list).isEmpty();
        verify(conversationService).registerStatus(any(Conversation.class), any(MessageStatus.class));
    }

    @Test
    void incomingMessageIsNotLogged() {
        expire(conversation(ConversationDirection.INCOMING, ReceiptStatus.OPPRETTET, ReceiptStatus.INNKOMMENDE_MOTTATT));

        assertThat(appender.list).isEmpty();
        verify(conversationService).registerStatus(any(Conversation.class), any(MessageStatus.class));
    }

    private void expire(Conversation conversation) {
        when(repo.findById(ID)).thenReturn(Optional.of(conversation));
        when(messageStatusFactory.getMessageStatus(ReceiptStatus.LEVETID_UTLOPT))
                .thenReturn(MessageStatus.of(ReceiptStatus.LEVETID_UTLOPT, EXPIRY));
        when(inRepository.findIdByMessageId(anyString())).thenReturn(Optional.empty());

        handler.setExpired(ID);
    }

    private static Conversation conversation(ConversationDirection direction, ReceiptStatus... statuses) {
        return new Conversation()
                .setConversationId(MESSAGE_ID)
                .setMessageId(MESSAGE_ID)
                .setSender("0192:874789542")
                .setSenderIdentifier("874789542")
                .setReceiver("0192:991825827")
                .setReceiverIdentifier("991825827")
                .setDirection(direction)
                .setServiceIdentifier(ServiceIdentifier.DPV)
                .setExpiry(EXPIRY)
                .setMessageStatuses(new HashSet<>(Arrays.stream(statuses)
                        .map(status -> MessageStatus.of(status, EXPIRY.minusHours(2)))
                        .toList()));
    }
}
