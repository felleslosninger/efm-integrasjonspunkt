package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.logging.Audit;
import no.difi.meldingsutveksling.logging.NextMoveMessageMarkers;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageService;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.status.MessageStatus;
import no.difi.meldingsutveksling.status.MessageStatusFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import static no.difi.meldingsutveksling.logging.MessageMarkerFactory.markerFrom;

@Component
public class DeadLetterQueueHandler {

    private final ConversationService conversationService;
    private final ObjectMapper objectMapper;
    private final MessageStatusFactory messageStatusFactory;
    private final DocumentConverter documentConverter;
    private final NextMoveMessageService messageService;

    public DeadLetterQueueHandler(
            ConversationService conversationService,
            ObjectMapper objectMapper,
            MessageStatusFactory messageStatusFactory,
            DocumentConverter documentConverter,
            @Lazy NextMoveMessageService messageService) {
        this.conversationService = conversationService;
        this.objectMapper = objectMapper;
        this.messageStatusFactory = messageStatusFactory;
        this.documentConverter = documentConverter;
        this.messageService = messageService;
    }

    void handleNextMoveMessage(NextMoveOutMessage message, String errorMsg) {
        MessageStatus ms = messageStatusFactory.getMessageStatus(ReceiptStatus.FEIL);
        ms.setDescription("Failed to deliver message - check raw receipt");
        ms.setRawReceipt(errorMsg);
        conversationService.registerStatus(message.getMessageId(), ms);
        messageService.deleteMessage(message.getMessageId());
    }

    void handleDlqMessage(byte[] message) {
        String messageId = "";
        String errorMsg = "";

        // Outgoing NextMove messages
        try {
            NextMoveOutMessage nextMoveMessage = objectMapper.readValue(message, NextMoveOutMessage.class);
            // Receiver is missing for DPI print without receiver identifier
            errorMsg = nextMoveMessage.getReceiverIdentifier() == null
                    ? "Request without receiver failed delivery over %s - Moved to DLQ".formatted(
                    nextMoveMessage.getServiceIdentifier())
                    : "Request to receiver '%s' failed delivery over %s - Moved to DLQ".formatted(
                    nextMoveMessage.getReceiverIdentifier(), nextMoveMessage.getServiceIdentifier());
            messageId = nextMoveMessage.getMessageId();
            auditError(errorMsg, nextMoveMessage);
            messageService.deleteMessage(messageId);
        } catch (JacksonException e) {
            // NOOP
        }

        // Messages attempted delivered to noark system
        try {
            StandardBusinessDocument sbd = documentConverter.unmarshallFrom(message);
            errorMsg = "Failed to forward message to noark system. Moved to DLQ.";
            Audit.error(errorMsg, markerFrom(sbd));
            messageId = sbd.getMessageId();
        } catch (Exception e) {
            // NOOP
        }

        conversationService.registerStatus(messageId, ReceiptStatus.FEIL, errorMsg);
    }

    /**
     * Logging must never stop the message from being deleted and marked as failed - an exception here would make
     * ActiveMQ redeliver the message from the DLQ over and over.
     */
    private static void auditError(String errorMsg, NextMoveOutMessage message) {
        try {
            Audit.error(errorMsg, NextMoveMessageMarkers.markerFrom(message));
        } catch (RuntimeException e) {
            Audit.error(errorMsg, e);
        }
    }
}
