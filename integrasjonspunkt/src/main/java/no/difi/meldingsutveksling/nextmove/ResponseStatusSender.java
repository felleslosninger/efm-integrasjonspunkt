package no.difi.meldingsutveksling.nextmove;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Slf4j
@Component
@RequiredArgsConstructor
public class ResponseStatusSender {

    private final ResponseStatusSenderProxy proxy;
    private final IntegrasjonspunktProperties props;
    @Qualifier("responseStatusSenderExecutor")
    private final TaskExecutor responseStatusSenderExecutor;

    /**
     * Sends the status to the sender of the message. When called inside a transaction, the status is
     * sent only after that transaction commits, so a rollback never reports MOTTATT/LEVERT for a message
     * that was not stored/removed. Without an active transaction the status is sent immediately.
     */
    public void queue(StandardBusinessDocument sbd, ServiceIdentifier si, ReceiptStatus status) {
        if (!props.getNextmove().getStatusServices().contains(si)) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send(sbd, si, status);
                }
            });
        } else {
            send(sbd, si, status);
        }
    }

    private void send(StandardBusinessDocument sbd, ServiceIdentifier si, ReceiptStatus status) {
        try {
            responseStatusSenderExecutor.execute(() -> {
                try {
                    proxy.queue(sbd, si, status);
                } catch (Exception e) {
                    log.error("Error sending status {} for messageId={} ({})", status, messageIdOf(sbd), si, e);
                }
            });
        } catch (TaskRejectedException e) {
            log.error("Could not schedule sending of status {} for messageId={} ({}): {}",
                status, messageIdOf(sbd), si, e.getMessage());
        }
    }

    /**
     * Logging must never throw: an SBD without header makes {@code getMessageId()} fail with an NPE.
     */
    private static String messageIdOf(StandardBusinessDocument sbd) {
        try {
            return sbd.getMessageId();
        } catch (RuntimeException e) {
            return "unknown";
        }
    }

}
