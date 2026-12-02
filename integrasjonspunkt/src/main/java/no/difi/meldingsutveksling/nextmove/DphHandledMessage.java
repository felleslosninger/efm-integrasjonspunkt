package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.nhn.adapter.model.IncomingMessage;

import java.time.OffsetDateTime;

/**
 * A DPH message that has been received or rejected, with the steps that remain before its notification can be
 * deleted.
 */
final class DphHandledMessage {
    final Integer herId;
    final IncomingMessage message;
    /**
     * When the message was handled, or its notification last came back.
     */
    OffsetDateTime lastSeenAt;
    DialogmeldingKvitteringMessage pendingApplicationReceipt;
    /**
     * The outgoing message of the pending ApplicationReceipt once it is created, so that it is not created again if
     * sending it fails.
     */
    NextMoveOutMessage applicationReceiptMessage;
    boolean downloaded;
    /**
     * Why the message was rejected, if it was.
     */
    KvitteringStatusMessage rejectionError;
    /**
     * The business document of a rejected message, if it could be read.
     */
    StandardBusinessDocument sbd;
    boolean rejectionRegistered;
    /**
     * Whether the rejected message is an ApplicationReceipt.
     */
    boolean applicationReceipt;
    /**
     * Whether registering the rejection has been attempted, so that a conversation found later may be from this
     * instance.
     */
    boolean rejectionRegistrationAttempted;
    /**
     * Whether completing the message after its notification was deleted has failed and been logged.
     */
    boolean completionFailureLogged;

    DphHandledMessage(Integer herId, IncomingMessage message, DialogmeldingKvitteringMessage pendingApplicationReceipt, OffsetDateTime handledAt) {
        this.herId = herId;
        this.message = message;
        this.pendingApplicationReceipt = pendingApplicationReceipt;
        this.lastSeenAt = handledAt;
    }
}
