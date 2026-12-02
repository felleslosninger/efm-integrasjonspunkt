package no.difi.meldingsutveksling.nextmove;

import lombok.AccessLevel;
import lombok.Getter;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.nhn.adapter.model.IncomingMessage;

import java.time.OffsetDateTime;

/**
 * A DPH message that has been received or rejected, with the steps that remain before its notification can be
 * deleted: registering the rejection, sending the ApplicationReceipt and marking the message as downloaded.
 */
@Getter
final class DphHandledMessage {
    private final Integer herId;
    private final IncomingMessage message;
    /**
     * Why the message was rejected, if it was.
     */
    private final KvitteringStatusMessage rejectionError;
    /**
     * The business document of a rejected message, if it could be read.
     */
    private final StandardBusinessDocument sbd;
    /**
     * Whether the rejected message is itself an ApplicationReceipt.
     */
    private final boolean rejectedApplicationReceipt;

    /**
     * The key {@link DphNotificationMemory} remembers the message by, which is set once it is remembered.
     */
    private String key;
    /**
     * When the message was handled, or its notification last came back.
     */
    private OffsetDateTime lastSeenAt;
    private DialogmeldingKvitteringMessage pendingApplicationReceipt;
    /**
     * The outgoing message of the pending ApplicationReceipt once it is created, so that it is not created again if
     * sending it fails.
     */
    private NextMoveOutMessage applicationReceiptMessage;
    private boolean downloaded;
    private boolean rejectionRegistered;
    /**
     * Whether registering the rejection has been attempted, so that a conversation found later may be from this
     * instance.
     */
    private boolean rejectionRegistrationAttempted;
    @Getter(AccessLevel.NONE)
    private boolean completionFailureLogged;

    private DphHandledMessage(Integer herId, IncomingMessage message, DialogmeldingKvitteringMessage pendingApplicationReceipt,
                              KvitteringStatusMessage rejectionError, StandardBusinessDocument sbd, boolean rejectedApplicationReceipt) {
        this.herId = herId;
        this.message = message;
        this.pendingApplicationReceipt = pendingApplicationReceipt;
        this.rejectionError = rejectionError;
        this.sbd = sbd;
        this.rejectedApplicationReceipt = rejectedApplicationReceipt;
    }

    /**
     * @param applicationReceipt the ApplicationReceipt to send, if any
     */
    static DphHandledMessage received(Integer herId, IncomingMessage message, DialogmeldingKvitteringMessage applicationReceipt) {
        return new DphHandledMessage(herId, message, applicationReceipt, null, null, false);
    }

    /**
     * A message that has been received or rejected before, also by another instance, which has answered it.
     */
    static DphHandledMessage onlyToBeMarkedAsDownloaded(Integer herId, IncomingMessage message) {
        return received(herId, message, null);
    }

    /**
     * @param applicationReceipt the ApplicationReceipt that rejects the message, if any
     * @param isApplicationReceipt whether the rejected message is itself an ApplicationReceipt
     */
    static DphHandledMessage rejected(Integer herId, IncomingMessage message, DialogmeldingKvitteringMessage applicationReceipt,
                                      KvitteringStatusMessage error, boolean isApplicationReceipt, StandardBusinessDocument sbd) {
        return new DphHandledMessage(herId, message, applicationReceipt, error, sbd, isApplicationReceipt);
    }

    boolean isRejected() {
        return rejectionError != null;
    }

    boolean hasPendingApplicationReceipt() {
        return pendingApplicationReceipt != null;
    }

    void rememberedAs(String key, OffsetDateTime now) {
        this.key = key;
        seen(now);
    }

    void seen(OffsetDateTime now) {
        this.lastSeenAt = now;
    }

    void rejectionRegistrationAttempted() {
        this.rejectionRegistrationAttempted = true;
    }

    void rejectionRegistered() {
        this.rejectionRegistered = true;
    }

    void applicationReceiptCreated(NextMoveOutMessage applicationReceiptMessage) {
        this.applicationReceiptMessage = applicationReceiptMessage;
    }

    /**
     * The ApplicationReceipt has been sent, or another instance has answered the message, so it is not sent here.
     */
    void answered() {
        this.pendingApplicationReceipt = null;
    }

    void markedAsDownloaded() {
        this.downloaded = true;
    }

    /**
     * @return whether completing the message after its notification was deleted fails for the first time, so that
     * the failure is logged in full only once
     */
    boolean completionFailedForTheFirstTime() {
        boolean first = !completionFailureLogged;
        completionFailureLogged = true;
        return first;
    }
}
