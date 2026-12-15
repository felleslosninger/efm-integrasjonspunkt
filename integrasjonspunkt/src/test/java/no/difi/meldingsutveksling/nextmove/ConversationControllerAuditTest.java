package no.difi.meldingsutveksling.nextmove;

import net.logstash.logback.marker.LogstashMarker;
import no.difi.meldingsutveksling.logging.Audit;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.meldingsutveksling.status.ConversationRepository;
import no.difi.meldingsutveksling.status.service.ConversationController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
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
 * Deleting a conversation is audit logged. A message still waiting in the queue can then not get its status
 * registered, and the log must show that the client deleted the conversation.
 * <p>
 * Mocks {@link Audit} with a thread-local static mock, since log output can not be captured reliably while test
 * classes run concurrently.
 */
class ConversationControllerAuditTest {

    private final MockedStatic<Audit> audit = mockStatic(Audit.class);
    private final ConversationRepository conversationRepository = mock(ConversationRepository.class);
    private final ConversationController controller = new ConversationController(conversationRepository);

    @AfterEach
    void closeAudit() {
        audit.close();
    }

    @Test
    void deleteByIdIsAudited() {
        // A DPI conversation: the receiver is a person, identified by a national identity number
        Conversation conversation = ConversationTestData.dpiConversation();
        given(conversationRepository.findById(56L)).willReturn(Optional.of(conversation));

        controller.deleteById(56L);

        // The conversation is looked up before it is deleted, to have something to log
        var order = inOrder(conversationRepository);
        order.verify(conversationRepository).findById(56L);
        order.verify(conversationRepository).deleteById(56L);
        audit.verify(() -> Audit.info(eq(deleted(conversation)), marker()));
        audit.verifyNoMoreInteractions();
    }

    /**
     * Service identifier and direction are nullable. The audit line must not fail on them, since that would roll back
     * the delete - and these endpoints are the only way for the client to remove such a conversation.
     */
    @Test
    void deleteOfConversationWithoutServiceIdentifierAndDirectionIsAudited() {
        Conversation conversation = ConversationTestData.dpiConversation()
                .setServiceIdentifier(null)
                .setDirection(null);
        given(conversationRepository.findById(56L)).willReturn(Optional.of(conversation));

        controller.deleteById(56L);

        verify(conversationRepository).deleteById(56L);
        audit.verify(() -> Audit.info(
                eq("Conversation [id=56, messageId=%s, serviceIdentifier=null, direction=null] deleted by client"
                        .formatted(conversation.getMessageId())),
                marker()));
        audit.verifyNoMoreInteractions();
    }

    @Test
    void deleteByIdOfUnknownConversationIsAudited() {
        given(conversationRepository.findById(42L)).willReturn(Optional.empty());

        controller.deleteById(42L);

        verify(conversationRepository).deleteById(42L);
        audit.verify(() -> Audit.info("Client requested deletion of conversation [id=42], which does not exist"));
        audit.verifyNoMoreInteractions();
    }

    /**
     * The conversations of an incoming and an outgoing message may share a messageId, and both are deleted.
     */
    @Test
    void deleteByMessageIdAuditsEveryDeletedConversation() {
        Conversation outgoing = ConversationTestData.dpiConversation().setDirection(ConversationDirection.OUTGOING);
        Conversation incoming = ConversationTestData.dpoConversation().setMessageId(outgoing.getMessageId());
        given(conversationRepository.findByMessageId(outgoing.getMessageId())).willReturn(List.of(outgoing, incoming));

        controller.deleteByMessageId(outgoing.getMessageId());

        var order = inOrder(conversationRepository);
        order.verify(conversationRepository).findByMessageId(outgoing.getMessageId());
        order.verify(conversationRepository).deleteByMessageId(outgoing.getMessageId());
        audit.verify(() -> Audit.info(eq(deleted(outgoing)), marker()));
        audit.verify(() -> Audit.info(eq(deleted(incoming)), marker()));
        audit.verifyNoMoreInteractions();
    }

    @Test
    void deleteByMessageIdWithoutConversationsIsAudited() {
        given(conversationRepository.findByMessageId("unknown")).willReturn(List.of());

        controller.deleteByMessageId("unknown");

        verify(conversationRepository).deleteByMessageId("unknown");
        audit.verify(() -> Audit.info("Client requested deletion of conversations with messageId=unknown, but there are none"));
        audit.verifyNoMoreInteractions();
    }

    /**
     * The messageId is taken from the request path. A line break in it must not be able to make the audit line look
     * like two log lines.
     */
    @Test
    void controlCharactersInUnknownMessageIdAreReplaced() {
        given(conversationRepository.findByMessageId("a\r\nb")).willReturn(List.of());

        controller.deleteByMessageId("a\r\nb");

        audit.verify(() -> Audit.info("Client requested deletion of conversations with messageId=a__b, but there are none"));
        audit.verifyNoMoreInteractions();
    }

    /**
     * Sender and receiver must only be logged through the marker fields, where a national identity number is hashed.
     */
    @Test
    void auditTextDoesNotContainSenderOrReceiver() {
        Conversation conversation = ConversationTestData.dpiConversation();
        given(conversationRepository.findById(56L)).willReturn(Optional.of(conversation));
        given(conversationRepository.findByMessageId(conversation.getMessageId())).willReturn(List.of(conversation));
        assertThat(conversation.getReceiverIdentifier()).isNotBlank();
        assertThat(conversation.getSenderIdentifier()).isNotBlank();

        controller.deleteById(56L);
        controller.deleteByMessageId(conversation.getMessageId());

        audit.verify(() -> Audit.info(anyString(), any(LogstashMarker.class)), times(2));
        audit.verify(() -> Audit.info(contains(conversation.getReceiverIdentifier()), any(LogstashMarker.class)),
                never());
        audit.verify(() -> Audit.info(contains(conversation.getSenderIdentifier()), any(LogstashMarker.class)),
                never());
    }

    private static String deleted(Conversation conversation) {
        return "Conversation [id=%d, messageId=%s, serviceIdentifier=%s, direction=%s] deleted by client".formatted(
                conversation.getId(), conversation.getMessageId(), conversation.getServiceIdentifier(), conversation.getDirection());
    }

    private static LogstashMarker marker() {
        return any(LogstashMarker.class);
    }
}
