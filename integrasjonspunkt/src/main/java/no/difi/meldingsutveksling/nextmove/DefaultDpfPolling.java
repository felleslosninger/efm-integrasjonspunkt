package no.difi.meldingsutveksling.nextmove;

import io.micrometer.core.annotation.Timed;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.NextMoveConsts;
import no.difi.meldingsutveksling.api.DpfPolling;
import no.difi.meldingsutveksling.ks.svarinn.SvarInnService;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;

@Slf4j
@Order
@ConditionalOnProperty(name = "difi.move.fiks.inn.enable", havingValue = "true")
public class DefaultDpfPolling implements DpfPolling {

    private final SvarInnService svarInnService;
    private final SvarInnNextMoveForwarder svarInnNextMoveForwarder;

    public DefaultDpfPolling(SvarInnService svarInnService,
                             SvarInnNextMoveForwarder svarInnNextMoveForwarder) {
        this.svarInnService = svarInnService;
        this.svarInnNextMoveForwarder = svarInnNextMoveForwarder;
    }

    @Override
    @Timed
    public void poll() {
        svarInnService.getForsendelser().forEach(
            forsendelse -> {
                // Removed afterwards so the id does not stay on the scheduler thread. The try with resources is outermost,
                // since a resource is closed before its own catch runs, and the error log needs the correlation id
                try (var ignored = MDC.putCloseable(NextMoveConsts.CORRELATION_ID, forsendelse.getId())) {
                    try {
                        svarInnNextMoveForwarder.accept(forsendelse);
                    } catch (Exception e) {
                        log.error("Failed to process forsendelse with id={}", forsendelse.getId(), e);
                    }
                }
            });
    }
}
