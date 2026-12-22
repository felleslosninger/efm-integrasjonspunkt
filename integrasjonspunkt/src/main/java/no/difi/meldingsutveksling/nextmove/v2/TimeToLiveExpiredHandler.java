package no.difi.meldingsutveksling.nextmove.v2;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.api.MessagePersister;
import no.difi.meldingsutveksling.nextmove.ConversationDirection;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.meldingsutveksling.status.ConversationRepository;
import no.difi.meldingsutveksling.status.MessageStatusFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;

import static no.difi.meldingsutveksling.status.ConversationMarker.markerFrom;

@Slf4j
@Component
@RequiredArgsConstructor
public class TimeToLiveExpiredHandler {
    private final ConversationService conversationService;
    private final ConversationRepository repo;
    private final MessageStatusFactory messageStatusFactory;
    private final NextMoveMessageInRepository inRepository;
    private final BusinessMessageFileRepository businessMessageFileRepository;
    private final MessagePersister messagePersister;

    @Transactional
    public void setExpired(Long id) {
        repo.findById(id).ifPresent(this::setExpired);
    }

    private void setExpired(Conversation conversation) {
        warnIfNeverSent(conversation);
        conversationService.registerStatus(conversation,
                messageStatusFactory.getMessageStatus(ReceiptStatus.LEVETID_UTLOPT));

        String messageId = conversation.getMessageId();

        inRepository.findIdByMessageId(messageId).ifPresent(
                id -> {
                    try {
                        messagePersister.delete(messageId);
                    } catch (IOException e) {
                        log.warn(markerFrom(conversation), "Error deleting files in TimeToLiveExpiredHandler.setExpired() for expired message {}", messageId, e);
                    }

                    businessMessageFileRepository.deleteFilesByMessageId(id);
                    inRepository.deleteMessageById(id);
                }
        );
    }

    /**
     * An outgoing message that expires without ever having been sent, was either never sent by the client after it
     * created it, or sending it from the queue failed until it expired. The status alone does not tell which, and the
     * client may not be watching the status at all, so say so in the log.
     */
    private static void warnIfNeverSent(Conversation conversation) {
        if (conversation.getDirection() != ConversationDirection.OUTGOING
                || conversation.findStatus(ReceiptStatus.SENDT) != null) {
            return;
        }
        log.warn(markerFrom(conversation),
                "Message [id={}, serviceIdentifier={}] expired at {} without having been sent. Either the client never sent it"
                        + " (POST /api/messages/out/{messageId}) after creating it and uploading its files, or sending it failed"
                        + " until it expired - see the earlier log lines for the message",
                conversation.getMessageId(), conversation.getServiceIdentifier(), conversation.getExpiry());
    }
}
