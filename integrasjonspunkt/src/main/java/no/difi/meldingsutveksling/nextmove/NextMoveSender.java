package no.difi.meldingsutveksling.nextmove;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.api.ConversationStrategy;
import no.difi.meldingsutveksling.api.MessagePersister;
import no.difi.meldingsutveksling.domain.sbdh.SBDService;
import no.difi.meldingsutveksling.domain.sbdh.SBDUtil;
import no.difi.meldingsutveksling.nextmove.message.MessageFileNotFoundException;
import no.difi.meldingsutveksling.nextmove.v2.BusinessMessageFileRepository;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageOutRepository;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.status.Conversation;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Optional;
import java.util.Set;

import static no.difi.meldingsutveksling.logging.NextMoveMessageMarkers.markerFrom;

@Component
@Slf4j
@RequiredArgsConstructor
public class NextMoveSender {

    private final ConversationStrategyFactory strategyFactory;
    private final ConversationService conversationService;
    private final NextMoveMessageOutRepository messageRepo;
    private final BusinessMessageFileRepository businessMessageFileRepository;
    private final SBDService sbdService;
    private final TimeToLiveHelper timeToLiveHelper;
    private final MessagePersister messagePersister;

    public void send(NextMoveOutMessage msg) throws NextMoveException {
        if (!SBDUtil.isStatus(msg.getSbd()) && isAlreadySent(msg)) {
            log.warn(markerFrom(msg), "Message with id={} has already been sent - ignoring duplicate delivery from the queue",
                    msg.getMessageId());
        } else if (sbdService.isExpired(msg.getSbd())) {
            Optional<Conversation> conversation = conversationService.findConversation(msg.getMessageId());
            boolean alreadyExpired = conversation.map(c -> c.findStatus(ReceiptStatus.LEVETID_UTLOPT) != null).orElse(false);
            conversation.ifPresent(timeToLiveHelper::registerErrorStatusAndMessage);

            if (SBDUtil.isStatus(msg.getSbd())) {
                return;
            }
            // Same case as TimeToLiveExpiredHandler.warnIfNeverSent, when the queue gets to the message first. When the
            // TTL task got there first, it has already said so.
            if (!alreadyExpired) {
                log.warn(markerFrom(msg), "Message [id={}, serviceIdentifier={}] expired at {} without having been sent."
                                + " It was queued for sending, but sending it failed or did not happen until it expired"
                                + " - see the earlier log lines for the message",
                        msg.getMessageId(), msg.getServiceIdentifier(), msg.getSbd().getExpectedResponseDateTime().orElse(null));
            }
        } else {
            ConversationStrategy strategy = strategyFactory.getStrategy(msg.getServiceIdentifier())
                    .orElseThrow(() -> {
                        String errorStr = "Cannot send message - serviceIdentifier \"%s\" not supported".formatted(
                                msg.getServiceIdentifier());
                        log.error(markerFrom(msg), errorStr);
                        return new NextMoveRuntimeException(errorStr);
                    });

            boolean sentNow = sendUnlessFilesAreMissing(strategy, msg);

            if (SBDUtil.isStatus(msg.getSbd())) {
                return;
            }

            if (sentNow) {
                conversationService.registerStatus(msg.getMessageId(), ReceiptStatus.SENDT);
            }
        }

        try {
            messagePersister.delete(msg.getMessageId());
        } catch (IOException e) {
            log.warn("Error deleting files in NextMoveSender.send() from message with id={}", msg.getMessageId(), e);
        }

        messageRepo.findIdByMessageId(msg.getMessageId()).ifPresent(
                id -> {
                    businessMessageFileRepository.deleteFilesByMessageId(id);
                    messageRepo.deleteMessageById(id);
                }
        );
    }

    /**
     * Sending fails for good when the files of the message are gone: every redelivery from the queue would fail the
     * same way until {@code difi.move.queue.maximum-retry-hours} has passed. Why the files are gone decides what
     * happens:
     * <ul>
     * <li>The message got status SENDT in the meantime - another delivery of the same message from the queue sent it
     * and deleted the files after this delivery passed the check in {@link #send}. The message is delivered, so it is
     * not marked as failed, and only the clean-up is (re)done.</li>
     * <li>Otherwise the message can not be sent. A {@link QueueInterruptException} makes {@code InternalQueue}
     * register status FEIL and remove the message right away. If there is no conversation either, the message is
     * unknown to this database, and the error says that the queue may be shared with another integrasjonspunkt with the
     * same organization number, or that the message was queued before the messages were marked (see
     * {@code InternalQueue.QUEUED_BY_PROPERTY}).</li>
     * </ul>
     * A status message is left alone: its messageId belongs to the received message it is about, so neither the
     * status nor the files say anything about the status message itself.
     *
     * @return true if the message was sent now, false if it turned out to be sent already
     */
    private boolean sendUnlessFilesAreMissing(ConversationStrategy strategy, NextMoveOutMessage msg) throws NextMoveException {
        try {
            strategy.send(msg);
            return true;
        } catch (NextMoveException | RuntimeException e) {
            Optional<MessageFileNotFoundException> missingFile = findMissingFile(e);
            if (missingFile.isEmpty() || SBDUtil.isStatus(msg.getSbd())) {
                throw e;
            }
            Optional<Conversation> conversation = conversationService.findConversation(msg.getMessageId());
            if (conversation.map(NextMoveSender::hasStatusSendt).orElse(false)) {
                log.warn(markerFrom(msg), "Files of message with id={} are missing, but the message has already been sent - ignoring duplicate delivery from the queue",
                        msg.getMessageId());
                return false;
            }
            String error = "The files of the message are missing, and the message has not been sent: %s"
                    .formatted(missingFile.get().getMessage());
            if (conversation.isEmpty()) {
                // This integrasjonspunkt only takes messages marked with its own organization number, or not marked at
                // all, so the message is most likely from one of those two
                error += ". The message is not in the database of this integrasjonspunkt at all. It may have been queued"
                        + " by another integrasjonspunkt with its own database that shares the message queue"
                        + " (difi.move.queue.nextmove-name) with this one: either one with the same organization number"
                        + " (difi.move.org.number), or any of them if the message was queued by a version that did not"
                        + " mark the messages with the organization number. Give each integrasjonspunkt its own queue"
                        + " or its own ActiveMQ";
            }
            throw new QueueInterruptException(error);
        }
    }

    private static Optional<MessageFileNotFoundException> findMissingFile(Throwable t) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = t; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof MessageFileNotFoundException missingFile) {
                return Optional.of(missingFile);
            }
        }
        return Optional.empty();
    }

    /**
     * A message that has been sent is deleted together with its files right after sending. If the queue delivers it
     * again (for example because the acknowledgement was lost), sending it again would either fail because the files
     * are gone - and the message would end up as FEIL after the retries are exhausted, although it was delivered - or,
     * if the clean-up did not complete, send it a second time. Instead, the message is not sent again, and only the
     * clean-up is (re)done.
     * <p>
     * SENDT is only registered after a successful send, and a new message is rejected if a conversation with the same
     * messageId already exists (see {@code NextMoveValidator}), so SENDT can not stem from another message.
     */
    private boolean isAlreadySent(NextMoveOutMessage msg) {
        return conversationService.findConversation(msg.getMessageId())
                .map(NextMoveSender::hasStatusSendt)
                .orElse(false);
    }

    private static boolean hasStatusSendt(Conversation conversation) {
        return Optional.ofNullable(conversation.getMessageStatuses())
                .map(statuses -> statuses.stream().anyMatch(ms -> ReceiptStatus.SENDT.name().equals(ms.getStatus())))
                .orElse(false);
    }
}
