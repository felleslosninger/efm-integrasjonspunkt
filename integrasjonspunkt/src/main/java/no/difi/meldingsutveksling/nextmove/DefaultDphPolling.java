package no.difi.meldingsutveksling.nextmove;

import io.micrometer.core.annotation.Timed;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.DphPolling;
import no.difi.meldingsutveksling.api.NextMoveQueue;
import no.difi.meldingsutveksling.api.NextMoveQueue.EnqueueResult;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.BusinessMessage;
import no.difi.meldingsutveksling.domain.Iso6523;
import no.difi.meldingsutveksling.domain.NhnIdentifier;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.dph.DphService;
import no.difi.meldingsutveksling.dph.client.DphClientService;
import no.difi.meldingsutveksling.dph.client.DphException;
import no.difi.meldingsutveksling.dph.client.InvalidBusinessDocumentException;
import no.difi.meldingsutveksling.dph.client.domain.BusinessDocumentResponse;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageService;
import no.difi.meldingsutveksling.nhn.adapter.model.IncomingMessage;
import no.difi.meldingsutveksling.nhn.adapter.model.Notification;
import no.ks.fiks.hdir.FeilmeldingForApplikasjonskvittering;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Receives DPH messages by polling the NHN adapter for the unread notifications of each HER-id.
 * <p>
 * A NewMessage notification refers to a message whose business document is fetched and put on the local queue. An
 * automatic ApplicationReceipt is sent if needed, the message is marked as downloaded, which deletes the business
 * document in MSH, and finally the notification is deleted. A notification stays unread until it is deleted, so a
 * notification that could not be handled is retried on the next poll.
 * <p>
 * Since these are separate steps, a notification may come back for a message that has already been handled. Within
 * the lifetime of this instance, the steps that are done are remembered by {@link DphNotificationMemory}, so only the
 * remaining steps are retried, and a notification that has been handled or given up is only deleted again. A message
 * that has been put on the local queue is also recognized by its conversation, see {@link DphConversations}, or by
 * the local queue when another instance received it at the same time, so it is never received or answered again. A
 * rejected message gets an incoming conversation with the status FEIL before it is answered, so it is recognized the
 * same way. A message is recognized by the id of its business document, so a message that the sender sends again
 * with the same id is only marked as downloaded, and not answered. MSH may send old notifications again days later,
 * e.g. when the HER-id gets a new MSH configuration, when it may no longer have their messages. So a message whose NHN
 * message id is on an incoming conversation is only marked as downloaded, without being fetched.
 * <p>
 * Some handled messages leave no conversation of their own, so they are not recognized after a restart or on another
 * instance: a message rejected by two instances at the same time, a rejected message sent from this
 * integrasjonspunkt, whose conversation is the one of the sent message, and an ApplicationReceipt received while
 * {@code difi.move.feature.enable-receipts=false}. If the notification of such a message comes back, the message may
 * be rejected again, or its business document is not found and the notification is given up.
 * <p>
 * A message is rejected only for a fault in the message itself, see {@link DphFaults}, at once, with the error code
 * the adapter tells, e.g. for invalid XML or a missing patient, or because its business document is missing, has an
 * unknown type, or lacks its content. An invalid ApplicationReceipt is not answered. Any other error says nothing about
 * the message, so it is retried, like a message that is not found, until
 * {@code difi.move.dph.notification-retry-period} has passed since this instance first failed to handle the
 * notification. After that, the notification is deleted and the error is logged, but the message is neither rejected
 * nor marked as downloaded. A message or business document that is not found in MSH is retried the same way, but
 * given up once its notification is more than an hour old, since MSH only announces a message shortly before it can
 * be read.
 */
@Slf4j
@Order
@Component
@ConditionalOnProperty(name = "difi.move.feature.enableDPH", havingValue = "true")
@RequiredArgsConstructor
public class DefaultDphPolling implements DphPolling {

    /**
     * The most notifications the adapter deletes in one request.
     */
    static final int MAX_NOTIFICATIONS_TO_DELETE = 1000;

    /**
     * The most unread notifications fetched in one request, which is also the most the adapter and MSH return.
     */
    static final int MAX_NOTIFICATIONS_TO_FETCH = 1000;

    private final Clock clock;
    private final DphService dphService;
    private final NextMoveQueue nextMoveQueue;
    private final DphClientService dphClientService;
    private final NextMoveMessageService nextMoveMessageService;
    private final IntegrasjonspunktProperties properties;
    private final DphNotificationMemory memory;
    private final DphConversations conversations;
    private final DphApplicationReceipts applicationReceipts;

    /**
     * The HER-ids whose notifications could not be deleted on the last poll, so that the failure is logged in full only
     * once.
     */
    private final Set<Integer> herIdsFailingToDeleteNotifications = ConcurrentHashMap.newKeySet();

    /**
     * The HER-ids whose notifications could not be fetched on the last poll, so that the failure is logged in full only
     * once.
     */
    private final Set<Integer> herIdsFailingToPoll = ConcurrentHashMap.newKeySet();

    /**
     * The HER-ids whose full page of unread notifications could not be handled or deleted on the last poll.
     */
    private final Set<Integer> herIdsWithStuckNotifications = ConcurrentHashMap.newKeySet();

    @Override
    @Timed
    public void poll() {
        memory.forgetWhatIsTooOldToMatter();

        for (Integer herId : properties.getDph().getHerIds()) {
            try {
                pollForHerId(herId);
                if (herIdsFailingToPoll.remove(herId)) {
                    log.info("DPH - Polling for notifications works again for HER-id = {}", herId);
                }
            } catch (Exception e) {
                if (herIdsFailingToPoll.add(herId)) {
                    log.error("DPH - Polling for notifications failed for HER-id = {}", herId, e);
                } else {
                    log.debug("DPH - Polling for notifications failed again for HER-id = {}: {}", herId, e.getMessage());
                }
            }
        }
    }

    private void pollForHerId(@NotNull Integer herId) {
        Iso6523 onBehalfOf = dphService.getOnBehalfOf(NhnIdentifier.herId(herId));
        List<Notification> notifications = dphClientService.getUnreadNotifications(onBehalfOf, herId, MAX_NOTIFICATIONS_TO_FETCH);

        List<Notification> finished = handleNotifications(onBehalfOf, herId, notifications);
        completeMessagesWhoseNotificationsAreGone(onBehalfOf, herId, notifications);
        deleteNotifications(onBehalfOf, herId, finished);
    }

    /**
     * @return the notifications that have been handled or given up, which are to be deleted
     */
    private List<Notification> handleNotifications(Iso6523 onBehalfOf, Integer herId, List<Notification> notifications) {
        List<Notification> finished = new ArrayList<>();
        int newlyFinished = 0;
        for (Notification notification : notifications) {
            if (memory.isFinished(notification)) {
                log.debug("DPH - Deleting notification that has been handled or given up again: notification = {}", notification);
                finished.add(notification);
            } else if (handleOrGiveUp(onBehalfOf, herId, notification)) {
                finished.add(notification);
                newlyFinished++;
            }
        }
        warnIfStuck(herId, notifications.size(), newlyFinished);
        return finished;
    }

    /**
     * @return whether the notification has been handled or given up, rather than to be retried on the next poll
     */
    private boolean handleOrGiveUp(Iso6523 onBehalfOf, Integer herId, Notification notification) {
        try {
            handleNotification(onBehalfOf, herId, notification);
            memory.finished(notification);
            return true;
        } catch (Exception e) {
            return memory.registerFailure(herId, notification, e);
        }
    }

    /**
     * At most {@link #MAX_NOTIFICATIONS_TO_FETCH} unread notifications are fetched. If none of a full page can
     * be finished, e.g. because they are retried or cannot be deleted, newer notifications may not be fetched at all.
     */
    private void warnIfStuck(Integer herId, int fetched, int newlyFinished) {
        if (fetched >= MAX_NOTIFICATIONS_TO_FETCH && newlyFinished == 0) {
            if (herIdsWithStuckNotifications.add(herId)) {
                log.warn("DPH - None of the {} unread notifications of HER-id = {} could be handled or deleted. " +
                    "Newer notifications may not be fetched until they are: see the errors logged for them", fetched, herId);
            }
        } else if (herIdsWithStuckNotifications.remove(herId)) {
            log.info("DPH - Notifications of HER-id = {} are handled again", herId);
        }
    }

    /**
     * Completes the handled messages of the HER-id whose notifications did not come back, e.g. because another
     * instance found the message handled, marked it as downloaded and deleted its notification. Otherwise an
     * ApplicationReceipt that this instance has not sent yet would never be sent.
     */
    private void completeMessagesWhoseNotificationsAreGone(Iso6523 onBehalfOf, Integer herId, List<Notification> notifications) {
        for (DphHandledMessage handled : memory.getHandledWithoutNotification(herId, notifications)) {
            try {
                complete(onBehalfOf, handled);
                memory.forget(handled);
                log.debug("DPH message completed after its notification was deleted: incomingMessage = {}", handled.message);
            } catch (Exception e) {
                if (handled.completionFailureLogged) {
                    log.debug("DPH - Completing message failed again, it is retried on the next poll: incomingMessage = {}", handled.message);
                } else {
                    handled.completionFailureLogged = true;
                    log.warn("DPH - Completing message whose notification has been deleted failed. It is retried on every poll " +
                        "for up to {}: incomingMessage = {}", memory.getMemoryPeriod(), handled.message, e);
                }
            }
        }
    }

    private void handleNotification(Iso6523 onBehalfOf, Integer herId, Notification notification) {
        switch (notification.getType()) {
            case NEW_MESSAGE -> handleNewMessage(onBehalfOf, herId, notification);
            // MSH refused the message before it reached us, so there is no business document to fetch or answer
            case REFUSED_MESSAGE ->
                log.warn("DPH - MSH refused a message to HER-id = {}: notification = {}", herId, notification);
            // The statuses of sent messages are fetched by DphStatusStrategy, so these are only acknowledged
            case MESSAGE_SENT_STATE_UPDATED, MESSAGE_APPREC_INFO_UPDATED, MESSAGE_DELIVERY_STATE_UPDATED ->
                log.debug("DPH - Status of a sent message updated: notification = {}", notification);
            // E.g. UNKNOWN, a type from a newer MSH that the adapter or this version does not know
            default ->
                log.warn("DPH - Unknown notification type, the notification is deleted: notification = {}", notification);
        }
    }

    private void handleNewMessage(Iso6523 onBehalfOf, Integer herId, Notification notification) {
        String messageId = notification.getRelatedMessageId();
        if (messageId == null) {
            log.warn("DPH - Ignoring NewMessage notification without message id: notification = {}", notification);
            return;
        }

        DphHandledMessage handled = memory.findHandled(herId, notification);
        if (handled != null) {
            log.debug("DPH message has already been handled, only the remaining steps are retried: incomingMessage = {}", handled.message);
            complete(onBehalfOf, handled);
            return;
        }
        if (conversations.isHandled(messageId)) {
            // E.g. a notification that MSH sends again, up to days later, when the HER-id gets a new MSH
            // configuration: the message has been received or rejected, also by an earlier version or another
            // instance, so MSH is not asked for it, which may no longer have it. It is marked as downloaded, in
            // case that failed before.
            if (memory.isFailing(notification)) {
                log.debug("DPH message has already been received or rejected, marking it as downloaded again: notification = {}", notification);
            } else {
                log.info("DPH message has already been received or rejected, and is only marked as downloaded: notification = {}", notification);
            }
            markAsDownloaded(onBehalfOf, herId, messageId, notification);
            return;
        }
        Optional<DphHandledMessage> received = receiveOrReject(onBehalfOf, herId, notification, messageId);
        if (received.isPresent()) {
            memory.handled(herId, notification, received.get());
            complete(onBehalfOf, received.get());
        }
    }

    /**
     * @return the received or rejected message, or nothing if there is no message to complete
     */
    private Optional<DphHandledMessage> receiveOrReject(Iso6523 onBehalfOf, Integer herId, Notification notification, String messageId) {
        Optional<IncomingMessage> found = fetchMessage(onBehalfOf, herId, notification, messageId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        IncomingMessage incomingMessage = found.get();
        if (conversations.isHandled(incomingMessage)) {
            log.info("DPH message has already been received or rejected, and is only marked as downloaded: incomingMessage = {}", incomingMessage);
            return Optional.of(onlyToBeMarkedAsDownloaded(herId, incomingMessage));
        }
        return receive(onBehalfOf, herId, notification, incomingMessage);
    }

    /**
     * @return the message, or nothing if it is not found in MSH and is not expected to turn up
     */
    private Optional<IncomingMessage> fetchMessage(Iso6523 onBehalfOf, Integer herId, Notification notification, String messageId) {
        IncomingMessage incomingMessage;
        try {
            incomingMessage = dphClientService.getMessage(onBehalfOf, herId, messageId);
        } catch (DphException e) {
            if (!e.isNotFound()) {
                throw e;
            }
            if (memory.mayBecomeReadable(notification)) {
                throw new DphRetryLaterException("The message of the notification is not found in MSH.", e);
            }
            log.warn("DPH - The message of the notification has not been found in MSH. It has probably been received " +
                "already, so the notification is deleted: notification = {}", notification);
            return Optional.empty();
        }
        if (memory.isFailing(notification)) {
            log.debug("DPH message fetched again: incomingMessage={}", incomingMessage);
        } else {
            log.info("DPH message received: incomingMessage={}", incomingMessage);
        }
        return Optional.of(incomingMessage);
    }

    /**
     * Fetches the business document of the message and puts it on the local queue, or rejects the message if the
     * fault is in the message itself.
     *
     * @return the received or rejected message, or nothing if receiving it has been given up
     */
    private Optional<DphHandledMessage> receive(Iso6523 onBehalfOf, Integer herId, Notification notification, IncomingMessage incomingMessage) {
        BusinessDocumentResponse response = null;
        EnqueueResult result;
        try {
            response = dphClientService.receiveBusinessDocument(onBehalfOf, incomingMessage.getId());
            result = enqueueBusinessDocument(incomingMessage, response);
        } catch (Exception e) {
            return rejectOrRetry(herId, notification, incomingMessage, response, e);
        } finally {
            closeAsic(response);
        }
        return Optional.of(received(herId, incomingMessage, response, result));
    }

    private DphHandledMessage received(Integer herId, IncomingMessage incomingMessage, BusinessDocumentResponse response, EnqueueResult result) {
        warnIfIdsDiffer(incomingMessage, response.getSbd());
        if (result == EnqueueResult.DUPLICATE) {
            // Another instance received the message at the same time, and answers it
            log.info("DPH message has just been received by another instance, and is only marked as downloaded: incomingMessage = {}", incomingMessage);
            return onlyToBeMarkedAsDownloaded(herId, incomingMessage);
        }

        // The message is received, so nothing that fails from here on may reject it
        conversations.saveNhnMessageId(incomingMessage);
        DialogmeldingKvitteringMessage applicationReceipt = applicationReceipts.forReceived(incomingMessage,
            DphApplicationReceipts.isApplicationReceipt(incomingMessage, response), result == EnqueueResult.EXPIRED);
        return new DphHandledMessage(herId, incomingMessage, applicationReceipt, now());
    }

    /**
     * Rejects the message if receiving it failed because of a fault in the message itself. Any other error is retried
     * on the next poll, until it is given up.
     *
     * @return the rejected message, or nothing if receiving it has been given up
     */
    private Optional<DphHandledMessage> rejectOrRetry(Integer herId, Notification notification, IncomingMessage incomingMessage,
                                                      BusinessDocumentResponse response, Exception e) {
        if (DphFaults.isNotFound(e)) {
            retryOrGiveUpBusinessDocumentNotFound(notification, incomingMessage, e);
            return Optional.empty();
        }
        if (!DphFaults.isFaultInMessage(e)) {
            retryOrGiveUpErrorNotInMessage(notification, incomingMessage, e);
            return Optional.empty();
        }
        return Optional.of(rejected(herId, incomingMessage, response, e));
    }

    /**
     * Like the message, its business document may not be readable yet. Rejecting the message after that would answer
     * a message that may already have been received.
     */
    private void retryOrGiveUpBusinessDocumentNotFound(Notification notification, IncomingMessage incomingMessage, Exception e) {
        if (memory.mayBecomeReadable(notification)) {
            throw new DphRetryLaterException("The business document of the message is not found in MSH.", e);
        }
        if (memory.isRetryPeriodOver(notification)) {
            log.error("DPH - The business document has not been found in MSH within the retry period of {}. " +
                "The message is not rejected, and the notification is deleted: incomingMessage = {}", getRetryPeriod(), incomingMessage, e);
        } else {
            log.warn("DPH - The business document of the message has not been found in MSH, and the notification " +
                "is old. The message has probably been received already, so it is not rejected, and the notification " +
                "is deleted: incomingMessage = {}", incomingMessage);
        }
    }

    /**
     * E.g. the adapter, MSH or the database is unavailable, or the integrasjonspunkt and the adapter do not trust each
     * other: rejecting the message would tell the sender that it is invalid.
     */
    private void retryOrGiveUpErrorNotInMessage(Notification notification, IncomingMessage incomingMessage, Exception e) {
        if (!memory.isRetryPeriodOver(notification)) {
            throw new DphRetryLaterException("Receiving the message failed because of an error that is not in the message.", e);
        }
        log.error("DPH - Receiving the message has failed within the retry period of {} because of an error that is not in " +
            "the message. It is neither rejected nor marked as downloaded, so it is left in MSH, and the notification is deleted. " +
            "The message must be followed up manually: incomingMessage = {}", getRetryPeriod(), incomingMessage, e);
    }

    private DphHandledMessage rejected(Integer herId, IncomingMessage incomingMessage, BusinessDocumentResponse response, Exception e) {
        KvitteringStatusMessage error = DphApplicationReceipts.rejectionError(incomingMessage, e);
        // The adapter tells an invalid ApplicationReceipt, which MSH may not have flagged as one
        boolean applicationReceipt = DphApplicationReceipts.isApplicationReceipt(incomingMessage, response)
            || DphFaults.findFault(e).isInvalidApplicationReceipt();
        DphHandledMessage rejected = new DphHandledMessage(herId, incomingMessage,
            applicationReceipts.forRejected(incomingMessage, applicationReceipt, error), now());
        rejected.rejectionError = error;
        rejected.applicationReceipt = applicationReceipt;
        rejected.sbd = response != null ? response.getSbd() : null;
        return rejected;
    }

    /**
     * A message that has been received or rejected before, also by another instance, which has answered it.
     */
    private DphHandledMessage onlyToBeMarkedAsDownloaded(Integer herId, IncomingMessage incomingMessage) {
        return new DphHandledMessage(herId, incomingMessage, null, now());
    }

    /**
     * Registers a rejected message, sends the ApplicationReceipt, if any, and marks the message as downloaded. A step
     * that is done is not repeated if the notification comes back.
     */
    private void complete(Iso6523 onBehalfOf, DphHandledMessage handled) {
        if (handled.rejectionError != null && !handled.rejectionRegistered) {
            conversations.registerRejection(handled);
            handled.rejectionRegistered = true;
        }
        if (handled.pendingApplicationReceipt != null) {
            sendApplicationReceipt(handled);
        }
        if (!handled.downloaded) {
            markAsDownloaded(onBehalfOf, handled.herId, handled.message.getId(), handled.message);
            handled.downloaded = true;
        }
    }

    /**
     * The outgoing message is created once, so that it is not created again if sending it fails.
     */
    private void sendApplicationReceipt(DphHandledMessage handled) {
        if (handled.applicationReceiptMessage == null) {
            handled.applicationReceiptMessage = nextMoveMessageService.createMessage(applicationReceipts.createSbd(handled));
        }
        nextMoveMessageService.sendMessage(handled.applicationReceiptMessage);
        handled.pendingApplicationReceipt = null;
    }

    /**
     * Marks the message as downloaded, which deletes its business document in MSH. A message that is not found has
     * already been marked as downloaded. If the adapter or MSH refuses the request, retrying cannot help, so the
     * message is left in MSH.
     *
     * @param message the message or notification, which is logged
     */
    private void markAsDownloaded(Iso6523 onBehalfOf, Integer herId, String messageId, Object message) {
        try {
            dphClientService.markAsDownloaded(onBehalfOf, herId, messageId);
        } catch (DphException e) {
            if (e.isNotFound()) {
                log.info("DPH message has already been marked as downloaded: {}", message);
            } else if (DphFaults.isRefusedByAdapter(e)) {
                log.warn("DPH message cannot be marked as downloaded, and is left in MSH: {}", message, e);
            } else {
                throw e;
            }
        }
    }

    /**
     * Deletes the notifications, and forgets what is remembered about them. A notification that cannot be deleted
     * comes back on the next poll, and is handled again from what is remembered.
     */
    private void deleteNotifications(Iso6523 onBehalfOf, Integer herId, List<Notification> notifications) {
        if (notifications.isEmpty()) {
            return;
        }
        Exception failure = null;
        List<String> failedIds = new ArrayList<>();
        for (int from = 0; from < notifications.size(); from += MAX_NOTIFICATIONS_TO_DELETE) {
            List<Notification> chunk = notifications.subList(from, Math.min(from + MAX_NOTIFICATIONS_TO_DELETE, notifications.size()));
            List<String> notificationIds = chunk.stream().map(Notification::getNotificationId).toList();
            try {
                dphClientService.deleteNotifications(onBehalfOf, notificationIds);
            } catch (Exception e) {
                failure = failure == null ? e : failure;
                failedIds.addAll(notificationIds);
                continue;
            }
            memory.forgetDeleted(herId, chunk);
        }
        logDeletionFailure(herId, failure, failedIds);
    }

    /**
     * Logged once per poll, so that a chunk that fails and one that succeeds do not log on every poll.
     */
    private void logDeletionFailure(Integer herId, Exception failure, List<String> failedIds) {
        if (failure == null) {
            if (herIdsFailingToDeleteNotifications.remove(herId)) {
                log.info("DPH - Deleting notifications works again for HER-id = {}", herId);
            }
        } else if (herIdsFailingToDeleteNotifications.add(herId)) {
            log.error("DPH - Deleting handled notifications failed for HER-id = {}. They will come back on the next poll, " +
                "but are not handled again: notificationIds = {}", herId, failedIds, failure);
        } else {
            log.debug("DPH - Deleting handled notifications failed again for HER-id = {}: notificationIds = {}", herId, failedIds);
        }
    }

    /**
     * A message that has been received is recognized by the id of its business document in MSH, which should be the
     * message id in the business document. If they differ, the message may be received again if its notification
     * comes back after a restart.
     */
    private static void warnIfIdsDiffer(IncomingMessage incomingMessage, StandardBusinessDocument sbd) {
        String sbdMessageId = sbd.getMessageId();
        if (!incomingMessage.getBusinessDocumentId().equals(sbdMessageId)) {
            log.warn("DPH - The business document id in MSH, {}, differs from the message id in the business document, {}. " +
                "The message cannot be recognized as received if its notification comes back after a restart: incomingMessage = {}",
                incomingMessage.getBusinessDocumentId(), sbdMessageId, incomingMessage);
        }
    }

    /**
     * Deletes the temporary file of a large ASiC, which has been copied when the message was put on the queue.
     */
    private static void closeAsic(BusinessDocumentResponse response) {
        if (response != null && response.getEncryptedAsic() instanceof AutoCloseable asic) {
            try {
                asic.close();
            } catch (Exception e) {
                log.warn("DPH - Deleting the temporary file of the ASiC failed", e);
            }
        }
    }

    private EnqueueResult enqueueBusinessDocument(IncomingMessage incomingMessage, BusinessDocumentResponse response) {
        StandardBusinessDocument sbd = response.getSbd();
        if (sbd == null) {
            throw new InvalidBusinessDocumentException(FeilmeldingForApplikasjonskvittering.ANNEN_FEIL);
        }

        BusinessMessageType type;
        try {
            type = BusinessMessageType.fromType(sbd.getType());
        } catch (RuntimeException e) {
            throw new InvalidBusinessDocumentException(FeilmeldingForApplikasjonskvittering.IKKE_STOTTET_FORMAT, e);
        }
        log.debug("DPH {} received: incomingMessage={}, response={}", type, incomingMessage, response);

        return switch (type) {
            case DIALOGMELDING -> {
                if (!(sbd.getAny() instanceof BusinessMessage)) {
                    throw new InvalidBusinessDocumentException(FeilmeldingForApplikasjonskvittering.ANNEN_FEIL);
                }
                yield nextMoveQueue.enqueueIncomingMessage(sbd, ServiceIdentifier.DPH, response.getEncryptedAsic());
            }
            case DIALOGMELDING_KVITTERING -> receiveApplicationReceipt(sbd);
            default -> throw new InvalidBusinessDocumentException(FeilmeldingForApplikasjonskvittering.IKKE_STOTTET_FORMAT);
        };
    }

    private EnqueueResult receiveApplicationReceipt(StandardBusinessDocument sbd) {
        DialogmeldingKvitteringMessage message = sbd.getBusinessMessage(DialogmeldingKvitteringMessage.class)
            .filter(m -> m.getStatus() != null)
            .orElseThrow(() -> new InvalidBusinessDocumentException(FeilmeldingForApplikasjonskvittering.ANNEN_FEIL));

        conversations.registerApplicationReceiptStatus(message);

        if (properties.getFeature().isEnableReceipts()) {
            return nextMoveQueue.enqueueIncomingMessage(sbd, ServiceIdentifier.DPH);
        }
        log.info("Skipping ApplicationReceipt since difi.move.feature.enable-receipts=false");
        return EnqueueResult.STATUS;
    }

    private Duration getRetryPeriod() {
        return properties.getDph().getNotificationRetryPeriod();
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }
}
