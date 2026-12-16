package no.difi.meldingsutveksling.nextmove;

import org.junit.jupiter.api.Test;
import org.springframework.jms.core.BrowserCallback;
import org.springframework.jms.core.JmsTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
    void warnsAtStartupAboutASingleMessage() {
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
     * The check runs on the main thread at startup, where any exception would stop the application.
     */
    @Test
    void neverStopsTheStartup() {
        JmsTemplate jmsTemplate = mock(JmsTemplate.class);
        when(jmsTemplate.browseSelected(anyString(), anyString(), any(BrowserCallback.class)))
                .thenThrow(new IllegalStateException("browse failed"));

        assertThatCode(new QueuedByOtherOrgNumberMonitor(jmsTemplate, "nextmove", "ActiveMQ.DLQ", OWN_ORG)::checkAtStartup)
                .doesNotThrowAnyException();
    }

    @Test
    void saysAtLeastWhenTheCountingStopped() {
        assertThat(monitor.warning("ActiveMQ.DLQ", Map.of(OTHER_ORG, QueuedByOtherOrgNumberMonitor.MAX_COUNTED), false))
                .hasValueSatisfying(warning -> assertThat(warning)
                        .contains("Queue ActiveMQ.DLQ has at least " + QueuedByOtherOrgNumberMonitor.MAX_COUNTED + " messages"));
    }
}
