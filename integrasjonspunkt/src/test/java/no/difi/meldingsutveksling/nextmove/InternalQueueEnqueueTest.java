package no.difi.meldingsutveksling.nextmove;

import jakarta.jms.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.jms.core.MessagePostProcessor;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class InternalQueueEnqueueTest {

    private static final String ORG_NUMBER = "910075918";

    @Mock private JmsTemplate jmsTemplate;
    @Mock private NextMoveSender nextMoveSender;
    @Mock private ObjectMapper objectMapper;
    @Mock private DeadLetterQueueHandler deadLetterQueueHandler;
    @Mock private NextMoveOutMessage message;

    @InjectMocks private InternalQueue internalQueue;

    /**
     * The listeners only take messages marked with the organization number of this integrasjonspunkt (or not marked at
     * all), so that integrasjonspunkt sharing a queue do not take each other's messages.
     */
    @Test
    void enqueuedMessageIsMarkedWithOrganizationNumberOfThisIntegrasjonspunkt() throws Exception {
        ReflectionTestUtils.setField(internalQueue, "nextmoveQueue", "nextmove");
        ReflectionTestUtils.setField(internalQueue, "orgNumber", ORG_NUMBER);
        Message jmsMessage = mock(Message.class);

        internalQueue.enqueueNextMove(message);

        ArgumentCaptor<MessagePostProcessor> postProcessor = ArgumentCaptor.forClass(MessagePostProcessor.class);
        verify(jmsTemplate).convertAndSend(eq("nextmove"), any(byte[].class), postProcessor.capture());
        postProcessor.getValue().postProcessMessage(jmsMessage);
        verify(jmsMessage).setStringProperty(InternalQueue.QUEUED_BY_PROPERTY, ORG_NUMBER);
    }
}
