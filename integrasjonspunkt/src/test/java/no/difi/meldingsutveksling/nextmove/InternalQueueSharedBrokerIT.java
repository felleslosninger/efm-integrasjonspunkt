package no.difi.meldingsutveksling.nextmove;

import jakarta.jms.BytesMessage;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.config.JmsConfiguration;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.activemq.autoconfigure.ActiveMQProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jms.annotation.EnableJms;
import org.springframework.jms.config.DefaultJmsListenerContainerFactory;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Several integrasjonspunkt, each with its own database, may share one ActiveMQ broker and, with the default queue
 * names, the queues on it. Against a real (embedded) broker and the listener setup from {@link JmsConfiguration}, this
 * test checks that {@link InternalQueue} only takes the messages it queued itself, plus messages queued before
 * {@link InternalQueue#QUEUED_BY_PROPERTY} existed, and leaves the messages of the other integrasjonspunkt on the queue.
 */
@SpringJUnitConfig(InternalQueueSharedBrokerIT.Config.class)
@TestPropertySource(properties = {
        "difi.move.org.number=" + InternalQueueSharedBrokerIT.OWN_ORG,
        "difi.move.queue.nextmove-name=" + InternalQueueSharedBrokerIT.NEXTMOVE_QUEUE,
        "difi.move.queue.dlq-name=" + InternalQueueSharedBrokerIT.DLQ
})
class InternalQueueSharedBrokerIT {

    static final String OWN_ORG = "910075918";
    static final String OTHER_ORG = "991825827";
    static final String NEXTMOVE_QUEUE = "nextmove";
    static final String DLQ = "ActiveMQ.DLQ";

    private static final long TIMEOUT_MS = 10_000;

    @Autowired private JmsTemplate jmsTemplate;
    @Autowired private InternalQueue internalQueue;
    @Autowired private NextMoveSender nextMoveSender;
    @Autowired private DeadLetterQueueHandler deadLetterQueueHandler;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void takesOwnAndLegacyMessagesButLeavesThoseQueuedByAnotherIntegrasjonspunkt() throws Exception {
        NextMoveOutMessage enqueued = message();
        NextMoveOutMessage own = message();
        NextMoveOutMessage legacy = message();
        NextMoveOutMessage other = message();

        internalQueue.enqueueNextMove(enqueued);
        send(NEXTMOVE_QUEUE, own, OWN_ORG);
        send(NEXTMOVE_QUEUE, legacy, null);
        send(NEXTMOVE_QUEUE, other, OTHER_ORG);

        verify(nextMoveSender, timeout(TIMEOUT_MS)).send(enqueued);
        verify(nextMoveSender, timeout(TIMEOUT_MS)).send(own);
        verify(nextMoveSender, timeout(TIMEOUT_MS)).send(legacy);
        verify(nextMoveSender, after(1000).never()).send(other);
        assertThat(messageIdsOn(NEXTMOVE_QUEUE)).contains(other.getMessageId());
    }

    @Test
    void deadLetterQueueOnlyTakesOwnAndLegacyDeadLetters() throws Exception {
        NextMoveOutMessage own = message();
        NextMoveOutMessage legacy = message();
        NextMoveOutMessage other = message();

        send(DLQ, own, OWN_ORG);
        send(DLQ, legacy, null);
        send(DLQ, other, OTHER_ORG);

        verify(deadLetterQueueHandler, timeout(TIMEOUT_MS)).handleDlqMessage(payloadOf(own));
        verify(deadLetterQueueHandler, timeout(TIMEOUT_MS)).handleDlqMessage(payloadOf(legacy));
        verify(deadLetterQueueHandler, after(1000).never()).handleDlqMessage(payloadOf(other));
        assertThat(messageIdsOn(DLQ)).contains(other.getMessageId());
    }

    private NextMoveOutMessage message() {
        String messageId = UUID.randomUUID().toString();
        NextMoveOutMessage message = mock(NextMoveOutMessage.class);
        when(message.getMessageId()).thenReturn(messageId);
        when(objectMapper.readValue(argThat((byte[] bytes) -> bytes != null && messageId.equals(new String(bytes, StandardCharsets.UTF_8))),
                eq(NextMoveOutMessage.class))).thenReturn(message);
        doAnswer(invocation -> {
            invocation.<OutputStream>getArgument(0).write(messageId.getBytes(StandardCharsets.UTF_8));
            return null;
        }).when(objectMapper).writeValue(any(OutputStream.class), eq(message));
        return message;
    }

    private void send(String queue, NextMoveOutMessage message, String queuedBy) {
        jmsTemplate.send(queue, session -> {
            BytesMessage jmsMessage = session.createBytesMessage();
            jmsMessage.writeBytes(message.getMessageId().getBytes(StandardCharsets.UTF_8));
            if (queuedBy != null) {
                jmsMessage.setStringProperty(InternalQueue.QUEUED_BY_PROPERTY, queuedBy);
            }
            return jmsMessage;
        });
    }

    private static byte[] payloadOf(NextMoveOutMessage message) {
        return argThat(bytes -> bytes != null && message.getMessageId().equals(new String(bytes, StandardCharsets.UTF_8)));
    }

    private List<String> messageIdsOn(String queue) {
        return jmsTemplate.browse(queue, (session, browser) -> {
            List<String> ids = new ArrayList<>();
            var messages = browser.getEnumeration();
            while (messages.hasMoreElements()) {
                BytesMessage message = (BytesMessage) messages.nextElement();
                byte[] bytes = new byte[(int) message.getBodyLength()];
                message.readBytes(bytes);
                ids.add(new String(bytes, StandardCharsets.UTF_8));
            }
            return ids;
        });
    }

    @Configuration
    @EnableJms
    static class Config {

        private final JmsConfiguration jmsConfiguration = new JmsConfiguration();

        @Bean
        ActiveMQConnectionFactory activeMqConnectionFactory() {
            ActiveMQProperties activeMQProperties = new ActiveMQProperties();
            activeMQProperties.setBrokerUrl("vm://internal-queue-shared-broker-it?broker.persistent=false&broker.useJmx=false");
            return jmsConfiguration.activeMqConnectionFactory(activeMQProperties, integrasjonspunktProperties());
        }

        @Bean(name = {"jmsListenerContainerFactory", "myJmsContainerFactory"})
        DefaultJmsListenerContainerFactory myJmsContainerFactory(ActiveMQConnectionFactory activeMqConnectionFactory) {
            return jmsConfiguration.myJmsContainerFactory(activeMqConnectionFactory, integrasjonspunktProperties());
        }

        @Bean
        JmsTemplate jmsTemplate(ActiveMQConnectionFactory activeMqConnectionFactory) {
            return new JmsTemplate(activeMqConnectionFactory);
        }

        @Bean
        NextMoveSender nextMoveSender() {
            return mock(NextMoveSender.class);
        }

        @Bean
        DeadLetterQueueHandler deadLetterQueueHandler() {
            return mock(DeadLetterQueueHandler.class);
        }

        @Bean
        ObjectMapper objectMapper() {
            return mock(ObjectMapper.class);
        }

        @Bean
        InternalQueue internalQueue(JmsTemplate jmsTemplate, NextMoveSender nextMoveSender, ObjectMapper objectMapper,
                                    DeadLetterQueueHandler deadLetterQueueHandler) {
            return new InternalQueue(jmsTemplate, nextMoveSender, objectMapper, deadLetterQueueHandler);
        }

        private static IntegrasjonspunktProperties integrasjonspunktProperties() {
            IntegrasjonspunktProperties.Queue queue = new IntegrasjonspunktProperties.Queue();
            queue.setConcurrency(2);
            queue.setMaximumRetryHours(1);
            queue.setNextmoveName(NEXTMOVE_QUEUE);
            queue.setDlqName(DLQ);

            IntegrasjonspunktProperties properties = new IntegrasjonspunktProperties();
            properties.setQueue(queue);
            return properties;
        }
    }
}
