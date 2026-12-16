package no.difi.meldingsutveksling.receipt;

import jakarta.jms.TextMessage;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.meldingsutveksling.status.MessageStatus;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jms.connection.CachingConnectionFactory;
import org.springframework.jms.core.JmsTemplate;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Several integrasjonspunkt, each with its own database, may share one ActiveMQ broker and, with the default queue
 * name, the status queue. The ids on the queue are database ids, which overlap between the databases. Against a real
 * (embedded) broker, this test checks that each {@link StatusQueue} only reads and removes its own statuses, and the
 * statuses queued before {@link StatusQueue#QUEUED_BY_PROPERTY} existed.
 */
class StatusQueueSharedBrokerIT {

    private static final String ORG_A = "910075918";
    private static final String ORG_B = "991825827";

    private static CachingConnectionFactory connectionFactory;

    private String queueName;
    private StatusQueue statusQueueA;
    private StatusQueue statusQueueB;

    @BeforeAll
    static void startBroker() {
        // As in production (JmsConfiguration): no prefetch, and no cached consumers that would keep taking messages
        ActiveMQConnectionFactory activeMqConnectionFactory = new ActiveMQConnectionFactory(
                "vm://status-queue-shared-broker-it?broker.persistent=false&broker.useJmx=false");
        activeMqConnectionFactory.getPrefetchPolicy().setQueuePrefetch(0);
        connectionFactory = new CachingConnectionFactory(activeMqConnectionFactory);
        connectionFactory.setCacheConsumers(false);
    }

    @AfterAll
    static void stopBroker() {
        connectionFactory.destroy();
    }

    @BeforeEach
    void setUp() {
        // A queue of its own for each test, so that statuses left by one test do not affect the next
        queueName = "STATUS-" + UUID.randomUUID();
        statusQueueA = statusQueue(ORG_A, queueName);
        statusQueueB = statusQueue(ORG_B, queueName);
    }

    @Test
    void sameIdInBothDatabasesIsReadAndRemovedByEachIntegrasjonspunktSeparately() {
        enqueue(statusQueueA, 42L);
        enqueue(statusQueueB, 42L);
        enqueue(statusQueueB, 7L);

        assertThat(statusQueueA.receiveStatus()).contains(42L);
        assertThat(statusQueueB.receiveStatus()).contains(42L);

        assertThat(statusQueueA.removeStatus(42L)).isTrue();
        assertThat(statusQueueA.receiveStatus()).isEmpty();
        assertThat(statusQueueB.receiveStatus()).contains(42L);

        assertThat(statusQueueB.removeStatus(42L)).isTrue();
        assertThat(statusQueueB.receiveStatus()).contains(7L);
    }

    @Test
    void statusOfAnotherIntegrasjonspunktIsNeitherReadNorRemoved() {
        enqueue(statusQueueB, 42L);

        assertThat(statusQueueA.receiveStatus()).isEmpty();
        assertThat(statusQueueA.removeStatus(42L)).isFalse();
        assertThat(statusQueueB.receiveStatus()).contains(42L);
    }

    @Test
    void statusQueuedBeforeTheMarkingIsReadByBoth() {
        jmsTemplate().send(queueName, session -> {
            TextMessage message = session.createTextMessage("42");
            message.setJMSCorrelationID("42");
            return message;
        });

        assertThat(statusQueueA.receiveStatus()).contains(42L);
        assertThat(statusQueueB.receiveStatus()).contains(42L);
        assertThat(statusQueueB.removeStatus(42L)).isTrue();
        assertThat(statusQueueA.receiveStatus()).isEmpty();
    }

    @Test
    void usesConfiguredQueueName() {
        enqueue(statusQueueA, 42L);

        assertThat(statusQueue(ORG_A, "STATUS-" + UUID.randomUUID()).receiveStatus()).isEmpty();
        assertThat(statusQueue(ORG_A, queueName).receiveStatus()).isEqualTo(Optional.of(42L));
    }

    private static void enqueue(StatusQueue statusQueue, Long id) {
        MessageStatus status = mock(MessageStatus.class);
        when(status.getStatus()).thenReturn(ReceiptStatus.LEVERT.name());
        when(status.getId()).thenReturn(id);
        Conversation conversation = mock(Conversation.class);
        when(conversation.getServiceIdentifier()).thenReturn(ServiceIdentifier.DPO);
        when(conversation.getMessageStatuses()).thenReturn(Set.of(status));

        statusQueue.enqueueStatus(status, conversation);
    }

    private static StatusQueue statusQueue(String orgNumber, String queueName) {
        IntegrasjonspunktProperties props = new IntegrasjonspunktProperties();
        props.setFeature(new IntegrasjonspunktProperties.FeatureToggle());
        props.getFeature().setStatusQueueIncludes(Set.of(ServiceIdentifier.DPO));
        props.setQueue(new IntegrasjonspunktProperties.Queue());
        props.getQueue().setStatusName(queueName);
        props.setOrg(new IntegrasjonspunktProperties.Organization());
        props.getOrg().setNumber(orgNumber);
        return new StatusQueue(jmsTemplate(), props);
    }

    private static JmsTemplate jmsTemplate() {
        return new JmsTemplate(connectionFactory);
    }
}
