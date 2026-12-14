package no.difi.meldingsutveksling.status;

import com.google.common.collect.ImmutableList;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.exceptions.TransientErrors;
import org.springframework.scheduling.SchedulingTaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static java.util.stream.Collectors.collectingAndThen;
import static java.util.stream.Collectors.toList;

/**
 * Periodically checks  for DPI receipts.
 */
@RequiredArgsConstructor
@Slf4j
public class DpiStatusPolling {

    private final IntegrasjonspunktProperties properties;
    private final SchedulingTaskExecutor dpiReceiptExecutor;
    private final DpiReceiptService dpiReceiptService;

    @Getter(lazy = true) private final List<String> mpcIdList = fetchMpcIdList();

    private List<String> fetchMpcIdList() {
        int mpcConcurrency = properties.getDpi().getMpcConcurrency();

        if (mpcConcurrency > 1) {
            return IntStream.range(0, mpcConcurrency)
                    .mapToObj(p -> properties.getDpi().getMpcId() + "-" + p)
                    .collect(collectingAndThen(toList(), ImmutableList::copyOf));
        } else {
            return Collections.singletonList(properties.getDpi().getMpcId());
        }
    }


    @Scheduled(fixedDelayString = "${difi.move.dpi.pollingrate}")
    public void dpiReceiptsScheduledTask() {
        if (properties.getFeature().isEnableReceipts() && properties.getFeature().isEnableDPI()) {
            Map<String, Future<?>> futures = new LinkedHashMap<>();
            getMpcIdList().forEach(mpcId -> futures.put(mpcId, submitHandleReceipts(mpcId)));

            // Waits for every async handleReceipts to complete, also when one of them fails, in order to avoid the
            // schedule to fire again and cause concurrent consumption of the MPC(s).
            for (Map.Entry<String, Future<?>> future : futures.entrySet()) {
                try {
                    future.getValue().get();
                } catch (ExecutionException e) {
                    logPollingFailure(future.getKey(), e.getCause());
                } catch (InterruptedException e) {
                    // The application is shutting down
                    Thread.currentThread().interrupt();
                    log.debug("Interrupted while waiting for polling of DPI receipts to complete");
                    return;
                }
            }
        }
    }

    /**
     * Receipts that were not fetched stay at corner 2 and are fetched at the next polling. A transient failure (see
     * {@link TransientErrors}) is therefore logged as a warning without stack trace (the stack trace is logged on debug).
     * Anything else is logged as an error with stack trace.
     */
    private static void logPollingFailure(String mpcId, Throwable cause) {
        TransientErrors.describe(cause).ifPresentOrElse(
                transientError -> {
                    log.warn("Polling of DPI receipts for mpcId={} failed, will retry at next polling: {}",
                            mpcId, transientError);
                    log.debug("Polling of DPI receipts for mpcId={} failed", mpcId, cause);
                },
                () -> log.error("Polling of DPI receipts for mpcId={} failed", mpcId, cause));
    }

    private Future<?> submitHandleReceipts(String mpcId) {
        return dpiReceiptExecutor.submit(() -> dpiReceiptService.handleReceipts(mpcId));
    }
}
