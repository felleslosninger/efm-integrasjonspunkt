package no.difi.meldingsutveksling.nextmove;

import jakarta.jms.Message;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.Enumeration;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static no.difi.meldingsutveksling.nextmove.InternalQueue.QUEUED_BY_PROPERTY;

/**
 * Warns about messages on the NextMove queue and the dead letter queue that are marked with another organization
 * number than {@code difi.move.org.number}, see {@link InternalQueue#QUEUED_BY_PROPERTY}. This integrasjonspunkt never
 * takes them:
 * <ul>
 * <li>If the queue is shared with other integrasjonspunkt, they are theirs. Many of them at the head of the queue
 * delay the messages of this integrasjonspunkt, because ActiveMQ only reads a limited number of messages from a queue
 * at a time ({@code maxPageSize}, 200 by default). The warning makes that visible before it happens.</li>
 * <li>If {@code difi.move.org.number} has been changed, they were queued with the old organization number, and stay on
 * the queue until they are removed manually - also on the embedded broker, which keeps its messages on disk.</li>
 * </ul>
 */
@Slf4j
@Component
public class QueuedByOtherOrgNumberMonitor {

    /**
     * Half of ActiveMQ's default {@code maxPageSize}.
     */
    static final int WARNING_THRESHOLD = 100;

    /**
     * The most messages counted on one queue. This only limits the counting here: the broker may read more of the queue
     * into memory while browsing, and it only finds messages near the head of the queue, so the count is a lower bound.
     */
    static final int MAX_COUNTED = 1000;

    private static final long CHECK_INTERVAL_MS = 15 * 60 * 1000L;
    private static final long FIRST_CHECK_DELAY_MS = 30 * 1000L;

    private final JmsTemplate jmsTemplate;
    private final String nextmoveQueue;
    private final String dlq;
    private final String orgNumber;
    private final AtomicBoolean firstCheck = new AtomicBoolean(true);

    public QueuedByOtherOrgNumberMonitor(JmsTemplate jmsTemplate,
                                         @Value("${difi.move.queue.nextmove-name}") String nextmoveQueue,
                                         @Value("${difi.move.queue.dlq-name}") String dlq,
                                         @Value("${difi.move.org.number}") String orgNumber) {
        this.jmsTemplate = jmsTemplate;
        this.nextmoveQueue = nextmoveQueue;
        this.dlq = dlq;
        this.orgNumber = orgNumber;
    }

    /**
     * Runs on the scheduler, never on the main thread at startup: with a {@code failover:} broker URL, browsing waits
     * for as long as the broker is unreachable, and the application would not get ready meanwhile.
     * <p>
     * At the first check, shortly after startup, any such message is worth a warning: right after
     * {@code difi.move.org.number} has been changed is when messages with the old organization number can still be
     * removed or sent again. After that, only a pile-up is.
     */
    @Scheduled(fixedDelay = CHECK_INTERVAL_MS, initialDelay = FIRST_CHECK_DELAY_MS)
    public void checkQueues() {
        // Until a check has succeeded, for example because the broker was not reachable yet, the next one is the first
        if (check(firstCheck.get())) {
            firstCheck.set(false);
        }
    }

    /**
     * @return true if both queues could be checked
     */
    private boolean check(boolean firstCheck) {
        boolean checked = true;
        for (String queue : new String[]{nextmoveQueue, dlq}) {
            try {
                warning(queue, countQueuedByOtherOrgNumbers(queue), firstCheck).ifPresent(log::warn);
            } catch (RuntimeException e) {
                // Only a diagnostic: it must never stop the scheduled checks
                log.warn("Could not check queue {} for messages queued by other organization numbers: {}", queue, e.getMessage());
                checked = false;
            }
        }
        return checked;
    }

    /**
     * @return the number of messages per other organization number, at most {@link #MAX_COUNTED} in all
     */
    Map<String, Integer> countQueuedByOtherOrgNumbers(String queue) {
        String selector = "%s IS NOT NULL AND %s <> '%s'".formatted(QUEUED_BY_PROPERTY, QUEUED_BY_PROPERTY, orgNumber.replace("'", "''"));
        Map<String, Integer> counts = jmsTemplate.browseSelected(queue, selector, (session, browser) -> {
            Map<String, Integer> result = new TreeMap<>();
            Enumeration<?> messages = browser.getEnumeration();
            int counted = 0;
            while (counted < MAX_COUNTED && messages.hasMoreElements()) {
                Message message = (Message) messages.nextElement();
                if (message == null) {
                    // ActiveMQ's browser returns null instead of failing, for example when the browse ended meanwhile
                    break;
                }
                result.merge(message.getStringProperty(QUEUED_BY_PROPERTY), 1, Integer::sum);
                counted++;
            }
            return result;
        });
        return counts == null ? Collections.emptyMap() : counts;
    }

    Optional<String> warning(String queue, Map<String, Integer> counts, boolean firstCheck) {
        int total = counts.values().stream().mapToInt(Integer::intValue).sum();
        if (total == 0 || (!firstCheck && total < WARNING_THRESHOLD)) {
            return Optional.empty();
        }
        return Optional.of(("Queue %s has %s%d messages queued by other organization numbers than %s (%s), which this"
                + " integrasjonspunkt does not take. If difi.move.org.number has been changed, the messages queued with"
                + " the old organization number stay on the queue until they are removed manually. If the queue is shared"
                + " with other integrasjonspunkt, the messages are theirs, and many of them can delay the messages of this"
                + " integrasjonspunkt, because ActiveMQ only reads a limited number of messages from a queue at a time"
                + " (maxPageSize, 200 by default). Give each integrasjonspunkt its own queue (difi.move.queue.nextmove-name)"
                + " or its own ActiveMQ.")
                .formatted(queue, total >= MAX_COUNTED ? "at least " : "", total, orgNumber, counts));
    }
}
