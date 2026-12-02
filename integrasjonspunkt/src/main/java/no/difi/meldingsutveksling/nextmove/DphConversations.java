package no.difi.meldingsutveksling.nextmove;

import lombok.RequiredArgsConstructor;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.MessageInformable;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.NhnIdentifier;
import no.difi.meldingsutveksling.domain.PartnerIdentifier;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.nhn.adapter.model.IncomingMessage;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.meldingsutveksling.status.MessageStatus;
import no.difi.meldingsutveksling.status.MessageStatusFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The conversations of received DPH messages, by which a message that has been received or rejected is recognized,
 * also after a restart or on another instance, and the statuses that received ApplicationReceipts give sent messages.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "difi.move.feature.enableDPH", havingValue = "true")
@RequiredArgsConstructor
public class DphConversations {

    private final Clock clock;
    private final ConversationService conversationService;
    private final IntegrasjonspunktProperties properties;
    private final MessageStatusFactory messageStatusFactory;

    /**
     * Whether the message with the NHN message id has been received or rejected, also by an earlier version or another
     * instance.
     */
    boolean isHandled(String nhnMessageId) {
        return conversationService.hasConversationWithExternalSystemReference(nhnMessageId, ConversationDirection.INCOMING);
    }

    /**
     * The notification of a handled message comes back if deleting it failed. A received message is put on the local
     * queue with the id of its business document. Its conversation is incoming, unless the sender is on this
     * integrasjonspunkt too: then the conversation of the sent message is reused, and gets the status
     * INNKOMMENDE_MOTTATT when the message is received. A rejected message gets an incoming conversation too.
     * <p>
     * A message to several HER-ids on this integrasjonspunkt has one business document, so it is only received once.
     * So is a message that the sender sends again with the id of a business document that has been received or
     * rejected before, e.g. because it got no ApplicationReceipt: it is only marked as downloaded, and not answered.
     */
    boolean isHandled(IncomingMessage incomingMessage) {
        return conversationService.findConversation(incomingMessage.getBusinessDocumentId())
            .filter(conversation -> conversation.getDirection() == ConversationDirection.INCOMING
                || hasStatus(conversation, ReceiptStatus.INNKOMMENDE_MOTTATT))
            .isPresent();
    }

    /**
     * Saves the NHN message id on the conversation of the received message. The conversation of a sent message is
     * left alone, since its reference is used to poll its statuses. The message is received already, so a failure is
     * only logged.
     */
    void saveNhnMessageId(IncomingMessage incomingMessage) {
        try {
            conversationService.findConversation(incomingMessage.getBusinessDocumentId())
                .filter(conversation -> conversation.getDirection() == ConversationDirection.INCOMING)
                .ifPresent(conversation -> {
                    conversation.setExternalSystemReference(incomingMessage.getId());
                    conversationService.save(conversation);
                });
        } catch (Exception e) {
            log.warn("DPH - Saving the NHN message id on the conversation failed. The message is received anyway: incomingMessage = {}", incomingMessage, e);
        }
    }

    /**
     * Registers the rejected message as an incoming conversation with the status FEIL, before it is answered, so that
     * it is recognized as handled if its notification comes back, also after a restart or on another instance. The
     * conversation of a message sent from this integrasjonspunkt is left alone. If another instance has just handled
     * the message, it is not answered here.
     */
    void registerRejection(DphHandledMessage handled) {
        IncomingMessage incomingMessage = handled.message;
        String messageId = incomingMessage.getBusinessDocumentId();
        try {
            Optional<Conversation> existing = conversationService.findConversation(messageId);
            if (existing.isPresent() && existing.get().getDirection() != ConversationDirection.INCOMING) {
                return;
            }
            if (existing.isPresent() && !handled.rejectionRegistrationAttempted) {
                Conversation other = existing.get();
                if (hasStatus(other, ReceiptStatus.FEIL) || hasStatus(other, ReceiptStatus.INNKOMMENDE_MOTTATT)) {
                    // Another instance rejected or received the message since this instance found it not handled
                    log.info("DPH message has just been handled by another instance, and is only marked as downloaded: incomingMessage = {}", incomingMessage);
                    handled.pendingApplicationReceipt = null;
                    return;
                }
                // Another instance began to reject the message, but has not finished, e.g. because it stopped: the
                // rejection is finished and answered here, in case nobody else does
                log.info("DPH message is being rejected by another instance, which has not finished. It is rejected here too: incomingMessage = {}", incomingMessage);
            }
            // An incoming conversation exists if saving the NHN message id or registering the status failed before
            Conversation conversation = existing.orElse(null);
            if (conversation == null) {
                // Set before the conversation is created, so that it is taken as this instance's on the next try. If
                // creating it fails without creating it, and another instance rejects the message before then, both
                // answer it: like two instances rejecting it at the same time.
                handled.rejectionRegistrationAttempted = true;
                conversation = conversationService.registerConversation(rejectedMessage(handled));
            }
            if (conversation != null && conversation.getExternalSystemReference() == null) {
                conversation.setExternalSystemReference(incomingMessage.getId());
                conversationService.save(conversation);
            }
            conversationService.registerStatus(messageId, ReceiptStatus.FEIL,
                "Message was rejected when received: " + handled.rejectionError.getText());
        } catch (RuntimeException e) {
            if (DphFaults.isDatabaseUnavailable(e)) {
                throw e;
            }
            // E.g. an id too long for the database: the sender is answered anyway
            log.warn("DPH - Registering the rejected message failed. It is answered anyway, but it may be rejected again " +
                "if its notification comes back after a restart: incomingMessage = {}", incomingMessage, e);
        }
    }

    private RejectedMessage rejectedMessage(DphHandledMessage handled) {
        IncomingMessage incomingMessage = handled.message;
        String messageId = incomingMessage.getBusinessDocumentId();
        StandardBusinessDocument sbd = handled.sbd;
        String defaultDocumentType = handled.applicationReceipt
            ? properties.getDph().getReceiptDocumentType()
            : properties.getDph().getDialogmeldingDocumentType();
        // The business document of a rejected message may lack any of these
        return new RejectedMessage(
            sbd != null ? valueOrDefault(sbd::getConversationId, messageId) : messageId,
            messageId,
            NhnIdentifier.herId(incomingMessage.getSenderHerId()),
            NhnIdentifier.herId(handled.herId),
            sbd != null ? valueOrDefault(sbd::getProcess, properties.getDph().getNhnProcess()) : properties.getDph().getNhnProcess(),
            sbd != null ? valueOrDefault(sbd::getDocumentType, defaultDocumentType) : defaultDocumentType,
            ConversationDirection.INCOMING,
            ServiceIdentifier.DPH,
            OffsetDateTime.now(clock).plusHours(properties.getDph().getDefaultTtlHours()));
    }

    private static String valueOrDefault(Supplier<String> value, String defaultValue) {
        try {
            String v = value.get();
            return v != null ? v : defaultValue;
        } catch (RuntimeException e) {
            return defaultValue;
        }
    }

    /**
     * Registers the status that the received ApplicationReceipt gives the message it answers, if that message was
     * sent from this integrasjonspunkt. An ApplicationReceipt answers a message that was sent, not one that was
     * received.
     */
    void registerApplicationReceiptStatus(DialogmeldingKvitteringMessage applicationReceipt) {
        conversationService.findConversation(applicationReceipt.getRelatedToMessageId())
            .filter(c -> c.getDirection() == ConversationDirection.OUTGOING)
            .ifPresent(c -> {
                MessageStatus status = switch (applicationReceipt.getStatus()) {
                    case DialogmeldingKvitteringStatus.OK ->
                        messageStatusFactory.getMessageStatus(ReceiptStatus.LEVERT, "Application receipt has been recieved.");
                    case DialogmeldingKvitteringStatus.REJECTED, DialogmeldingKvitteringStatus.OK_ERROR_IN_MESSAGE_PART ->
                        messageStatusFactory.getMessageStatus(ReceiptStatus.FEIL, "Message has been rejected by the application");
                };
                status.setRawReceipt(applicationReceipt.getRawReceipt());
                // Locked, so that instances receiving the ApplicationReceipt at the same time register the status once
                conversationService.registerStatusesWithLock(c, List.of(status));
            });
    }

    private static boolean hasStatus(Conversation conversation, ReceiptStatus status) {
        return conversation.getMessageStatuses() != null && conversation.findStatus(status) != null;
    }

    /**
     * The conversation of a rejected message.
     */
    @Value
    private static class RejectedMessage implements MessageInformable {
        String conversationId;
        String messageId;
        PartnerIdentifier sender;
        PartnerIdentifier receiver;
        String processIdentifier;
        String documentIdentifier;
        ConversationDirection direction;
        ServiceIdentifier serviceIdentifier;
        OffsetDateTime expiry;
    }
}
