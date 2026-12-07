package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.serviceregistry.ServiceRegistryUnavailableException;
import no.difi.move.common.io.pipe.Promise;
import no.difi.move.common.io.pipe.PromiseRuntimeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.web.client.HttpServerErrorException;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class InternalQueueTest {

    private static final byte[] PAYLOAD = "{}".getBytes();

    @Mock private JmsTemplate jmsTemplate;
    @Mock private NextMoveSender nextMoveSender;
    @Mock private ObjectMapper objectMapper;
    @Mock private DeadLetterQueueHandler deadLetterQueueHandler;
    @Mock private NextMoveOutMessage message;

    @InjectMocks private InternalQueue internalQueue;

    @BeforeEach
    void before() {
        given(objectMapper.readValue(PAYLOAD, NextMoveOutMessage.class)).willReturn(message);
    }

    /**
     * The exception must escape the listener so that ActiveMQ redelivers the message according to the redelivery
     * policy, instead of the message being put on the dead letter queue and marked as failed.
     */
    @Test
    void serviceRegistryUnavailableIsRethrownForRedelivery() throws Exception {
        doThrow(serviceRegistryUnavailable()).when(nextMoveSender).send(any());

        assertThatThrownBy(() -> internalQueue.nextMoveListener(PAYLOAD, null))
                .isInstanceOf(ServiceRegistryUnavailableException.class);
        verifyNoInteractions(deadLetterQueueHandler);
    }

    @Test
    void serviceRegistryUnavailableWrappedInNextMoveExceptionIsRethrownForRedelivery() throws Exception {
        doThrow(new NextMoveException(serviceRegistryUnavailable())).when(nextMoveSender).send(any());

        assertThatThrownBy(() -> internalQueue.nextMoveListener(PAYLOAD, null))
                .isInstanceOf(NextMoveRuntimeException.class)
                .hasRootCauseInstanceOf(HttpServerErrorException.class);
        verifyNoInteractions(deadLetterQueueHandler);
    }

    /**
     * Thrown directly by the conversation strategy (DPV): the message gets status FEIL and is removed, instead of being
     * redelivered until the retry period has passed.
     */
    @Test
    void queueInterruptExceptionRegistersErrorWithoutRedelivery() throws Exception {
        doThrow(new QueueInterruptException("Rejected")).when(nextMoveSender).send(any());

        assertThatCode(() -> internalQueue.nextMoveListener(PAYLOAD, null)).doesNotThrowAnyException();
        verify(deadLetterQueueHandler).handleNextMoveMessage(message, "Rejected");
    }

    @Test
    void queueInterruptExceptionInsidePromiseRegistersErrorWithoutRedelivery() throws Exception {
        doThrow(rejectedPromise(new QueueInterruptException("Status 400: invalid"))).when(nextMoveSender).send(any());

        assertThatCode(() -> internalQueue.nextMoveListener(PAYLOAD, null)).doesNotThrowAnyException();
        verify(deadLetterQueueHandler).handleNextMoveMessage(message, "Status 400: invalid");
    }

    /**
     * A status message has the same messageId as the received message it is about, so FEIL must not be registered and
     * nothing deleted for that messageId.
     */
    @Test
    void queueInterruptExceptionForStatusMessageDiscardsItWithoutTouchingReceivedMessage() throws Exception {
        given(message.getBusinessMessage()).willReturn(new StatusMessage(ReceiptStatus.MOTTATT));
        doThrow(new QueueInterruptException("Rejected")).when(nextMoveSender).send(any());

        assertThatCode(() -> internalQueue.nextMoveListener(PAYLOAD, null)).doesNotThrowAnyException();
        verifyNoInteractions(deadLetterQueueHandler);
    }

    @Test
    void otherExceptionInsidePromiseIsRethrownForRedelivery() throws Exception {
        PromiseRuntimeException rejected = rejectedPromise(new IllegalStateException("temporary"));
        doThrow(rejected).when(nextMoveSender).send(any());

        assertThatThrownBy(() -> internalQueue.nextMoveListener(PAYLOAD, null)).isSameAs(rejected);
        verifyNoInteractions(deadLetterQueueHandler);
    }

    private static PromiseRuntimeException rejectedPromise(Throwable cause) {
        try {
            new Promise<>((resolve, reject) -> reject.reject(cause), Runnable::run).await();
        } catch (PromiseRuntimeException e) {
            return e;
        }
        throw new AssertionError("Promise was not rejected");
    }

    private static ServiceRegistryUnavailableException serviceRegistryUnavailable() {
        return new ServiceRegistryUnavailableException("SR down", new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE));
    }
}
