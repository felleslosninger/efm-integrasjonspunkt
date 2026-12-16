package no.difi.meldingsutveksling.nextmove;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.event.EventListener;
import org.springframework.jms.core.BrowserCallback;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// Output capture is global, so tests running in parallel could take it from each other
@Isolated
@ExtendWith(OutputCaptureExtension.class)
class QueuedByOtherOrgNumberMonitorTest {

    private static final String OWN_ORG = "910075918";
    private static final String OTHER_ORG = "991825827";

    private final QueuedByOtherOrgNumberMonitor monitor =
            new QueuedByOtherOrgNumberMonitor(mock(JmsTemplate.class), "nextmove", "ActiveMQ.DLQ", OWN_ORG);

    /**
     * Right after difi.move.org.number has been changed, the messages queued with the old organization number are
     * still on the queue, and nothing else would ever say so.
     */
    @Test
    void warnsAtTheFirstCheckAboutASingleMessage() {
        assertThat(monitor.warning("nextmove", Map.of(OTHER_ORG, 1), true))
                .hasValueSatisfying(warning -> assertThat(warning)
                        .contains("Queue nextmove has 1 messages")
                        .contains(OWN_ORG)
                        .contains(OTHER_ORG + "=1")
                        .contains("difi.move.org.number has been changed"));
    }

    @Test
    void doesNotWarnWhenThereAreNone() {
        assertThat(monitor.warning("nextmove", Map.of(), true)).isEmpty();
        assertThat(monitor.warning("nextmove", Map.of(), false)).isEmpty();
    }

    /**
     * While running, only a pile-up is worth a warning: other integrasjonspunkt sharing the queue keep a few messages
     * on it all the time.
     */
    @Test
    void warnsWhileRunningOnlyWhenTheMessagesPileUp() {
        assertThat(monitor.warning("nextmove", Map.of(OTHER_ORG, QueuedByOtherOrgNumberMonitor.WARNING_THRESHOLD - 1), false))
                .isEmpty();
        assertThat(monitor.warning("nextmove", Map.of(OTHER_ORG, QueuedByOtherOrgNumberMonitor.WARNING_THRESHOLD), false))
                .hasValueSatisfying(warning -> assertThat(warning).contains("maxPageSize"));
    }

    /**
     * With a failover: broker URL, browsing waits for as long as the broker is unreachable. On the main thread at
     * startup, that would keep the application from getting ready.
     */
    @Test
    void neverChecksOnTheMainThreadAtStartup() throws Exception {
        Scheduled scheduled = QueuedByOtherOrgNumberMonitor.class.getMethod("checkQueues").getAnnotation(Scheduled.class);
        assertThat(scheduled.initialDelay()).isPositive();
        assertThat(QueuedByOtherOrgNumberMonitor.class.getMethods())
                .noneMatch(method -> method.isAnnotationPresent(EventListener.class));
    }

    @Test
    void warnsAboutASingleMessageOnlyAtTheFirstCheck(CapturedOutput output) {
        JmsTemplate jmsTemplate = mock(JmsTemplate.class);
        when(jmsTemplate.browseSelected(anyString(), anyString(), any(BrowserCallback.class))).thenReturn(Map.of(OTHER_ORG, 1));
        QueuedByOtherOrgNumberMonitor monitorWithOneMessage =
                new QueuedByOtherOrgNumberMonitor(jmsTemplate, "nextmove", "ActiveMQ.DLQ", OWN_ORG);

        monitorWithOneMessage.checkQueues();
        assertThat(output.getOut()).contains("Queue nextmove has 1 messages", "Queue ActiveMQ.DLQ has 1 messages");
        int afterFirstCheck = output.getOut().length();

        monitorWithOneMessage.checkQueues();
        assertThat(output.getOut().substring(afterFirstCheck)).doesNotContain("has 1 messages");
    }

    /**
     * A first check that failed, for example because the broker was not reachable yet, does not use up the warning.
     */
    @Test
    void warnsAboutASingleMessageAtTheFirstCheckThatSucceeds(CapturedOutput output) {
        JmsTemplate jmsTemplate = mock(JmsTemplate.class);
        when(jmsTemplate.browseSelected(anyString(), anyString(), any(BrowserCallback.class)))
                .thenThrow(new IllegalStateException("broker not reachable"))
                .thenThrow(new IllegalStateException("broker not reachable"))
                .thenReturn(Map.of(OTHER_ORG, 1));
        QueuedByOtherOrgNumberMonitor monitorWithOneMessage =
                new QueuedByOtherOrgNumberMonitor(jmsTemplate, "nextmove", "ActiveMQ.DLQ", OWN_ORG);

        monitorWithOneMessage.checkQueues();
        assertThat(output.getOut()).doesNotContain("has 1 messages");

        monitorWithOneMessage.checkQueues();
        assertThat(output.getOut()).contains("Queue nextmove has 1 messages", "Queue ActiveMQ.DLQ has 1 messages");
    }

    /**
     * Only a diagnostic: a failure must not end the scheduled checks.
     */
    @Test
    void neverThrows() {
        JmsTemplate jmsTemplate = mock(JmsTemplate.class);
        when(jmsTemplate.browseSelected(anyString(), anyString(), any(BrowserCallback.class)))
                .thenThrow(new IllegalStateException("browse failed"));

        assertThatCode(new QueuedByOtherOrgNumberMonitor(jmsTemplate, "nextmove", "ActiveMQ.DLQ", OWN_ORG)::checkQueues)
                .doesNotThrowAnyException();
    }

    @Test
    void saysAtLeastWhenTheCountingStopped() {
        assertThat(monitor.warning("ActiveMQ.DLQ", Map.of(OTHER_ORG, QueuedByOtherOrgNumberMonitor.MAX_COUNTED), false))
                .hasValueSatisfying(warning -> assertThat(warning)
                        .contains("Queue ActiveMQ.DLQ has at least " + QueuedByOtherOrgNumberMonitor.MAX_COUNTED + " messages"));
    }
}
