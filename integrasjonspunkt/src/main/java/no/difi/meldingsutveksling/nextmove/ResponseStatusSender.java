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

@Slf4j
@Component
@RequiredArgsConstructor
public class ResponseStatusSender {

    private final ResponseStatusSenderProxy proxy;
    private final IntegrasjonspunktProperties props;
    @Qualifier("responseStatusSenderExecutor")
    private final TaskExecutor responseStatusSenderExecutor;

    public void queue(StandardBusinessDocument sbd, ServiceIdentifier si, ReceiptStatus status) {
        if (!props.getNextmove().getStatusServices().contains(si)) {
            return;
        }
        try {
            responseStatusSenderExecutor.execute(() -> {
                try {
                    proxy.queue(sbd, si, status);
                } catch (Exception e) {
                    log.error("Error sending status {} ({})", status, si, e);
                }
            });
        } catch (TaskRejectedException e) {
            log.error("Could not schedule sending of status {} ({}): {}", status, si, e.getMessage());
        }
    }

}
