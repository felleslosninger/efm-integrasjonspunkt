package no.difi.meldingsutveksling.nextmove;

import net.logstash.logback.marker.LogstashMarker;
import no.difi.meldingsutveksling.logging.Audit;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageOutController;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageService;
import no.difi.meldingsutveksling.nextmove.v2.OnBehalfOfNormalizer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * The operations that change an outgoing message - create, send and delete - are audit logged, so that it can be
 * seen afterwards what the client did with a message.
 * <p>
 * Mocks {@link Audit} with a thread-local static mock, since log output can not be captured reliably while test
 * classes run concurrently.
 */
class NextMoveMessageOutControllerAuditTest {

    // A DPI message: the receiver is a person, identified by a national identity number
    private static final NextMoveOutMessage MESSAGE = StandardBusinessDocumentTestData.DPI_DIGITAL_MESSAGE;
    private static final String ID_AND_CHANNEL = "Message [id=%s, serviceIdentifier=DPI]".formatted(MESSAGE.getMessageId());

    private final MockedStatic<Audit> audit = mockStatic(Audit.class);
    private final NextMoveMessageService messageService = mock(NextMoveMessageService.class);
    private final NextMoveMessageOutController controller =
            new NextMoveMessageOutController(messageService, mock(OnBehalfOfNormalizer.class));

    @BeforeEach
    void before() {
        given(messageService.createMessage(MESSAGE.getSbd())).willReturn(MESSAGE);
        given(messageService.getMessage(MESSAGE.getMessageId())).willReturn(MESSAGE);
    }

    @AfterEach
    void closeAudit() {
        audit.close();
    }

    @Test
    void createIsAudited() {
        controller.createMessage(MESSAGE.getSbd(), "test-agent");

        audit.verify(() -> Audit.info(eq(ID_AND_CHANNEL + " created by client"), marker()));
        audit.verifyNoMoreInteractions();
    }

    @Test
    void sendIsAuditedAfterTheMessageIsQueued() {
        controller.sendMessage(MESSAGE.getMessageId());

        verify(messageService).sendMessage(MESSAGE);
        audit.verify(() -> Audit.info(eq(ID_AND_CHANNEL + " queued for sending by client"), marker()));
        audit.verifyNoMoreInteractions();
    }

    @Test
    void deleteIsAudited() {
        given(messageService.findMessage(MESSAGE.getMessageId())).willReturn(Optional.of(MESSAGE));

        controller.deleteMessage(MESSAGE.getMessageId());

        // The message is looked up before it is deleted, to have something to log
        var order = inOrder(messageService);
        order.verify(messageService).findMessage(MESSAGE.getMessageId());
        order.verify(messageService).deleteMessage(MESSAGE.getMessageId());
        audit.verify(() -> Audit.info(eq(ID_AND_CHANNEL + " deleted by client"), marker()));
        audit.verifyNoMoreInteractions();
    }

    /**
     * E.g. a message that has been sent: it is no longer among the outgoing messages. The request is still logged,
     * since it explains why a message that was still waiting in the queue lost its files.
     */
    @Test
    void deleteOfUnknownMessageIsAudited() {
        given(messageService.findMessage("unknown")).willReturn(Optional.empty());

        controller.deleteMessage("unknown");

        verify(messageService).deleteMessage("unknown");
        audit.verify(() -> Audit.info("Client requested deletion of message [id=unknown], which is not among the outgoing messages"));
        audit.verifyNoMoreInteractions();
    }

    /**
     * The id of an unknown message is taken from the request path. A line break in it must not be able to make the
     * audit line look like two log lines.
     */
    @Test
    void controlCharactersInUnknownMessageIdAreReplaced() {
        given(messageService.findMessage("a\r\nb")).willReturn(Optional.empty());

        controller.deleteMessage("a\r\nb");

        audit.verify(() -> Audit.info("Client requested deletion of message [id=a__b], which is not among the outgoing messages"));
        audit.verifyNoMoreInteractions();
    }

    /**
     * Sender and receiver must only be logged through the marker fields, where a national identity number is hashed.
     */
    @Test
    void auditTextDoesNotContainSenderOrReceiver() {
        given(messageService.findMessage(MESSAGE.getMessageId())).willReturn(Optional.of(MESSAGE));
        assertThat(MESSAGE.getReceiverIdentifier()).isNotBlank();
        assertThat(MESSAGE.getSenderIdentifier()).isNotBlank();

        controller.createMessage(MESSAGE.getSbd(), "test-agent");
        controller.sendMessage(MESSAGE.getMessageId());
        controller.deleteMessage(MESSAGE.getMessageId());

        audit.verify(() -> Audit.info(anyString(), any(LogstashMarker.class)), times(3));
        audit.verify(() -> Audit.info(contains(MESSAGE.getReceiverIdentifier()), any(LogstashMarker.class)),
                never());
        audit.verify(() -> Audit.info(contains(MESSAGE.getSenderIdentifier()), any(LogstashMarker.class)),
                never());
    }

    private static LogstashMarker marker() {
        return any(LogstashMarker.class);
    }
}
