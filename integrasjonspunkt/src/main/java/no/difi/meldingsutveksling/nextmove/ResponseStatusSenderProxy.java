package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.sbd.SBDFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

@Component
public class ResponseStatusSenderProxy {

    private final InternalQueue internalQueue;
    private final SBDFactory sbdFactory;

    public ResponseStatusSenderProxy(@Lazy InternalQueue internalQueue, SBDFactory sbdFactory) {
        this.internalQueue = internalQueue;
        this.sbdFactory = sbdFactory;
    }

    public void queue(StandardBusinessDocument sbd, ServiceIdentifier si, ReceiptStatus status) {
        StandardBusinessDocument statusDoc = sbdFactory.createStatusFrom(sbd, status);
        if (statusDoc != null) {
            NextMoveOutMessage out = NextMoveOutMessage.of(statusDoc, si);
            internalQueue.enqueueNextMove(out);
        }
    }

}
