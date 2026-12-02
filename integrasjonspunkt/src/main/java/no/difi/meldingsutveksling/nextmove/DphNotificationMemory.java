package no.difi.meldingsutveksling.nextmove;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.nhn.adapter.model.Notification;
import no.difi.meldingsutveksling.nhn.adapter.model.NotificationType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What {@link DefaultDphPolling} remembers about DPH notifications between polls, within the lifetime of this
 * instance: the notifications that fail and since when, the notifications that have been handled or given up but not
 * deleted yet, and the messages that have been received or rejected, with the steps that remain. Decides when a
 * failing notification is given up.
 * <p>
 * What is remembered about a notification is forgotten when it is deleted. If it was deleted some other way, it no
 * longer comes back, and is forgotten when it has not been seen for so long that it would have been given up anyway.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "difi.move.feature.enableDPH", havingValue = "true")
@RequiredArgsConstructor
public class DphNotificationMemory {

    /**
     * The shortest time handled messages and failing notifications are remembered, even if the retry period is
     * shorter, so that a message is not rejected again just because its notification comes back on the next poll.
     */
    static final Duration MIN_MEMORY_PERIOD = Duration.ofHours(1);

    /**
     * How long after its notification was created a message or business document that is not found in MSH may still
     * turn up. The creation time is set by MSH and compared with the local clock, so a local clock that is ahead by
     * about this much may give up a message that MSH has just announced.
     */
    static final Duration MAX_TIME_UNTIL_READABLE = Duration.ofHours(1);

    private final Clock clock;
    private final IntegrasjonspunktProperties properties;

    /**
     * The messages that have been received or rejected, by HER-id and NHN message id. They are remembered until their
     * notifications are deleted, or their remaining steps are completed or given up.
     */
    private final Map<String, DphHandledMessage> handledMessages = new ConcurrentHashMap<>();

    /**
     * When this instance first failed to handle a notification that is not handled yet, by notification id.
     */
    private final Map<String, OffsetDateTime> failingSince = new ConcurrentHashMap<>();

    /**
     * The notifications that have been handled or given up, but not deleted yet, with when they were last seen, by
     * notification id. A notification that comes back is only deleted again, so that it is neither handled nor logged
     * again on every poll.
     */
    private final Map<String, OffsetDateTime> finishedNotifications = new ConcurrentHashMap<>();

    /**
     * Remembers that the notification has been handled or given up, so that it is only deleted if it comes back.
     */
    void rememberFinished(Notification notification) {
        finishedNotifications.put(notification.getNotificationId(), now());
    }

    /**
     * Recalls whether the notification has been handled or given up, so that it is only deleted again. It is then
     * remembered for as long as it keeps coming back.
     */
    boolean recallFinished(Notification notification) {
        return finishedNotifications.replace(notification.getNotificationId(), now()) != null;
    }

    /**
     * Remembers the message that has been received or rejected for the notification. The steps that remain get a
     * retry period of their own.
     */
    void rememberHandled(Integer herId, Notification notification, DphHandledMessage handled) {
        String key = handledMessageKey(herId, notification.getRelatedMessageId());
        handled.rememberedAs(key, now());
        handledMessages.put(key, handled);
        failingSince.remove(notification.getNotificationId());
    }

    /**
     * Recalls the message that has been received or rejected for the notification, if any. It is then remembered for
     * as long as the notification keeps coming back.
     */
    DphHandledMessage recallHandled(Integer herId, Notification notification) {
        DphHandledMessage handled = handledMessages.get(handledMessageKey(herId, notification.getRelatedMessageId()));
        if (handled != null) {
            handled.seen(now());
        }
        return handled;
    }

    /**
     * @return the handled messages of the HER-id whose notifications are not among these, e.g. because another
     * instance deleted them
     */
    List<DphHandledMessage> getHandledWithoutNotification(Integer herId, List<Notification> notifications) {
        Set<String> comeBack = new HashSet<>();
        for (Notification notification : notifications) {
            if (isAboutHandledMessage(notification)) {
                comeBack.add(handledMessageKey(herId, notification.getRelatedMessageId()));
            }
        }
        return handledMessages.values().stream()
            .filter(handled -> handled.getHerId().equals(herId) && !comeBack.contains(handled.getKey()))
            .toList();
    }

    /**
     * Forgets the handled message, whose steps are all done.
     */
    void forget(DphHandledMessage handled) {
        handledMessages.remove(handled.getKey());
    }

    /**
     * Remembers when the notification first failed, and logs the failure in full the first time and when giving up,
     * so that a notification that fails on every poll does not flood the log. A notification is always retried at
     * least once, and a notification that is to be retried later is not given up here, since that has been decided
     * already. A notification that is given up is remembered as finished, and the remaining steps of its message are
     * given up with it.
     *
     * @return whether the retry period is over, so that the notification is given up and deleted
     */
    boolean registerFailure(Integer herId, Notification notification, Exception e) {
        boolean firstFailure = failingSince.putIfAbsent(notification.getNotificationId(), now()) == null;
        Throwable error = e instanceof DphRetryLaterException ? e.getCause() : e;

        if (!firstFailure && !(e instanceof DphRetryLaterException) && isRetryPeriodOver(notification)) {
            log.error("DPH - Handling notification failed, and the retry period of {} is over. " +
                "Giving up, the notification is deleted: notification = {}", getRetryPeriod(), notification, error);
            giveUpRemainingSteps(herId, notification);
            rememberFinished(notification);
            return true;
        }
        if (firstFailure && e instanceof DphRetryLaterException && DphFaults.isNotFound(error) && !isNew(notification)) {
            // E.g. one of many old notifications that MSH sends again: the message has probably been received already
            log.info("DPH - Handling notification failed: {} The notification is more than {} old, so it is given up " +
                "on the next poll: notification = {}", e.getMessage(), MAX_TIME_UNTIL_READABLE, notification);
        } else if (firstFailure) {
            log.warn("DPH - Handling notification failed: {} It is retried on every poll for up to {}: notification = {}",
                e.getMessage(), getRetryPeriod(), notification, error);
        } else {
            log.debug("DPH - Handling notification failed again: {} It is retried on the next poll: notification = {}",
                e.getMessage(), notification);
        }
        return false;
    }

    /**
     * @return whether handling the notification has failed before
     */
    boolean isFailing(Notification notification) {
        return failingSince.containsKey(notification.getNotificationId());
    }

    /**
     * Whether a message or business document that is not found in MSH may still turn up, so that it is retried. MSH
     * may announce a message shortly before it can be read. A notification that is older than that, e.g. one that MSH
     * sends again days later when the HER-id gets a new MSH configuration, is about a message that has probably been
     * received already, so it is given up on the next try. Every notification is retried at least once.
     */
    boolean mayBecomeReadable(Notification notification) {
        if (!isFailing(notification)) {
            return true;
        }
        if (isRetryPeriodOver(notification)) {
            return false;
        }
        return isNew(notification);
    }

    /**
     * Whether the notification is younger than {@link #MAX_TIME_UNTIL_READABLE}, or has no creation time.
     */
    private boolean isNew(Notification notification) {
        OffsetDateTime createdAt = notification.getCreatedAt();
        return createdAt == null || createdAt.plus(MAX_TIME_UNTIL_READABLE).isAfter(now());
    }

    boolean isRetryPeriodOver(Notification notification) {
        OffsetDateTime since = failingSince.get(notification.getNotificationId());
        return since != null && since.plus(getRetryPeriod()).isBefore(now());
    }

    /**
     * Forgets what is remembered about the notifications, which have been deleted.
     */
    void forgetDeleted(Integer herId, List<Notification> notifications) {
        for (Notification notification : notifications) {
            failingSince.remove(notification.getNotificationId());
            finishedNotifications.remove(notification.getNotificationId());
            if (isAboutHandledMessage(notification)) {
                handledMessages.remove(handledMessageKey(herId, notification.getRelatedMessageId()));
            }
        }
    }

    /**
     * Forgets the notifications and messages that have not been seen for so long that they would have been given up
     * anyway, and logs the steps that are given up with them.
     */
    void forgetWhatIsTooOldToMatter() {
        OffsetDateTime limit = now().minus(getMemoryPeriod());
        handledMessages.values().removeIf(handled -> {
            if (!handled.getLastSeenAt().isBefore(limit)) {
                return false;
            }
            logStepsGivenUp(handled, getMemoryPeriod());
            return true;
        });
        finishedNotifications.values().removeIf(lastSeenAt -> lastSeenAt.isBefore(limit));
        failingSince.values().removeIf(since -> since.isBefore(limit));
    }

    /**
     * Only a NewMessage notification has handled steps, a status notification may refer to the same message.
     */
    private static boolean isAboutHandledMessage(Notification notification) {
        return notification.getType() == NotificationType.NEW_MESSAGE && notification.getRelatedMessageId() != null;
    }

    /**
     * Gives up the remaining steps of the message of the notification, if any, so that they are neither completed nor
     * logged again if the notification cannot be deleted.
     */
    private void giveUpRemainingSteps(Integer herId, Notification notification) {
        if (isAboutHandledMessage(notification)) {
            DphHandledMessage handled = handledMessages.remove(handledMessageKey(herId, notification.getRelatedMessageId()));
            if (handled != null) {
                logStepsGivenUp(handled, getRetryPeriod());
            }
        }
    }

    /**
     * Logs each step of a received or rejected message that is given up, e.g. an ApplicationReceipt that could not
     * be sent, since the sender is then never answered.
     */
    private static void logStepsGivenUp(DphHandledMessage handled, Duration within) {
        if (handled.isRejected() && !handled.isRejectionRegistered()) {
            log.error("DPH - Giving up registering the rejection of the message, which failed within {}. " +
                "It may be rejected again if its notification comes back: incomingMessage = {}", within, handled.getMessage());
        }
        if (handled.hasPendingApplicationReceipt()) {
            log.error("DPH - Giving up the ApplicationReceipt of the message, which could not be sent within {}. " +
                "The sender is not answered: incomingMessage = {}, applicationReceipt = {}",
                within, handled.getMessage(), handled.getPendingApplicationReceipt());
        }
        if (!handled.isDownloaded()) {
            log.error("DPH - Giving up marking the message as downloaded, which failed within {}. " +
                "It is left in MSH: incomingMessage = {}", within, handled.getMessage());
        }
    }

    Duration getMemoryPeriod() {
        Duration memoryPeriod = getRetryPeriod().multipliedBy(2);
        return memoryPeriod.compareTo(MIN_MEMORY_PERIOD) < 0 ? MIN_MEMORY_PERIOD : memoryPeriod;
    }

    Duration getRetryPeriod() {
        return properties.getDph().getNotificationRetryPeriod();
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }

    private static String handledMessageKey(Integer herId, String messageId) {
        return herId + ":" + messageId;
    }
}
