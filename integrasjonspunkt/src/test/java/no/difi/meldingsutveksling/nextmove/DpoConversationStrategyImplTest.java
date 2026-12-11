package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.altinnv3.ProblemDetailsParser;
import no.difi.meldingsutveksling.altinnv3.dpo.AltinnDPOUploadService;
import no.difi.meldingsutveksling.altinnv3.dpo.BrokerApiException;
import no.difi.meldingsutveksling.altinnv3.dpo.MessageChannelRepository;
import no.difi.meldingsutveksling.api.AsicHandler;
import no.difi.meldingsutveksling.logging.Audit;
import no.difi.move.common.io.pipe.PromiseMaker;
import no.difi.move.common.io.pipe.PromiseRuntimeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.Marker;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatusCode;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.ResourceAccessException;

import java.net.ConnectException;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;

@ExtendWith(MockitoExtension.class)
class DpoConversationStrategyImplTest {

    @Mock private AltinnDPOUploadService altinnUploadService;
    @Mock private AsicHandler asicHandler;
    @Mock private MessageChannelRepository messageChannelRepository;
    @Mock private ObjectProvider<TransactionTemplate> transactionTemplateProvider;
    @Mock private TransactionTemplate transactionTemplate;
    @Mock private TransactionStatus transactionStatus;

    private DpoConversationStrategyImpl target;

    @BeforeEach
    void before() {
        lenient().when(transactionTemplateProvider.getIfAvailable()).thenReturn(transactionTemplate);
        lenient().when(transactionTemplate.execute(any()))
            .thenAnswer(invocation -> invocation.<TransactionCallback<Object>>getArgument(0).doInTransaction(transactionStatus));
        target = new DpoConversationStrategyImpl(
            altinnUploadService,
            asicHandler,
            new PromiseMaker(Runnable::run, transactionTemplateProvider),
            messageChannelRepository);
    }

    /**
     * With files the upload runs inside a promise. InternalQueue only stops redelivery when the QueueInterruptException
     * is the direct cause of the PromiseRuntimeException, so it must not be wrapped once more.
     */
    @Test
    void queueInterruptExceptionWithFilesIsDirectCauseOfPromiseRuntimeException() {
        NextMoveOutMessage message = NextMoveOutMessage.of(StandardBusinessDocumentTestData.ARKIVMELDING_SBD, ServiceIdentifier.DPO);
        message.setFiles(Set.of(new BusinessMessageFile().setFilename("arkivmelding.xml")));
        QueueInterruptException unknownSender = new QueueInterruptException("Sender matcher ikke konfigurerte systembrukere");
        doThrow(unknownSender).when(altinnUploadService).send(same(message.getSbd()), any());

        assertThatThrownBy(() -> target.send(message))
            .isInstanceOf(PromiseRuntimeException.class)
            .cause().isSameAs(unknownSender);
    }

    @Test
    void queueInterruptExceptionWithoutFilesIsThrownDirectly() {
        NextMoveOutMessage message = NextMoveOutMessage.of(StandardBusinessDocumentTestData.ARKIVMELDING_SBD, ServiceIdentifier.DPO);
        QueueInterruptException unknownSender = new QueueInterruptException("Sender matcher ikke konfigurerte systembrukere");
        doThrow(unknownSender).when(altinnUploadService).send(message.getSbd());

        assertThatThrownBy(() -> target.send(message)).isSameAs(unknownSender);
    }

    /**
     * BrokerApiClient turns an error response from Altinn into a BrokerApiException with the status.
     */
    @Test
    void transientErrorResponseWithFilesIsAuditLoggedAsWarningWithoutStackTrace() {
        NextMoveOutMessage message = NextMoveOutMessage.of(StandardBusinessDocumentTestData.ARKIVMELDING_SBD, ServiceIdentifier.DPO);
        message.setFiles(Set.of(new BusinessMessageFile().setFilename("arkivmelding.xml")));
        doThrow(brokerApiException(503)).when(altinnUploadService).send(same(message.getSbd()), any());

        try (MockedStatic<Audit> audit = mockStatic(Audit.class)) {
            assertThatThrownBy(() -> target.send(message)).isInstanceOf(PromiseRuntimeException.class);

            audit.verify(() -> Audit.warn(
                eq("Error sending message with messageId=%s to Altinn: ".formatted(message.getMessageId())
                    + "no.difi.meldingsutveksling.altinnv3.dpo.BrokerApiException: Broker api error: "
                    + "https://platform.altinn.example/broker/api/v1/filetransfer/ /broker/api/v1/filetransfer/: "
                    + "503 503 SERVICE_UNAVAILABLE, No body returned"),
                any()));
            audit.verifyNoMoreInteractions();
        }
    }

    @Test
    void transientErrorWithoutFilesIsAuditLoggedAsWarningWithoutStackTrace() {
        NextMoveOutMessage message = NextMoveOutMessage.of(StandardBusinessDocumentTestData.ARKIVMELDING_SBD, ServiceIdentifier.DPO);
        ResourceAccessException connectionRefused = new ResourceAccessException("I/O error on POST request",
            new ConnectException("Connection refused"));
        doThrow(connectionRefused).when(altinnUploadService).send(message.getSbd());

        try (MockedStatic<Audit> audit = mockStatic(Audit.class)) {
            assertThatThrownBy(() -> target.send(message)).isSameAs(connectionRefused);

            audit.verify(() -> Audit.warn(
                eq("Error sending message with messageId=%s to Altinn: ".formatted(message.getMessageId())
                    + "org.springframework.web.client.ResourceAccessException: I/O error on POST request "
                    + "(root cause: java.net.ConnectException: Connection refused)"),
                any()));
            audit.verifyNoMoreInteractions();
        }
    }

    @Test
    void otherErrorWithFilesIsAuditLoggedAsErrorWithStackTrace() {
        NextMoveOutMessage message = NextMoveOutMessage.of(StandardBusinessDocumentTestData.ARKIVMELDING_SBD, ServiceIdentifier.DPO);
        message.setFiles(Set.of(new BusinessMessageFile().setFilename("arkivmelding.xml")));
        BrokerApiException forbidden = brokerApiException(403);
        doThrow(forbidden).when(altinnUploadService).send(same(message.getSbd()), any());

        try (MockedStatic<Audit> audit = mockStatic(Audit.class)) {
            assertThatThrownBy(() -> target.send(message)).hasCauseReference(forbidden);

            audit.verify(() -> Audit.error(
                eq("Error sending message with messageId=%s to Altinn".formatted(message.getMessageId())),
                any(Marker.class),
                argThat((Throwable e) -> e.getCause() == forbidden)));
            audit.verifyNoMoreInteractions();
        }
    }

    @Test
    void otherErrorWithoutFilesIsAuditLoggedAsErrorWithStackTrace() {
        NextMoveOutMessage message = NextMoveOutMessage.of(StandardBusinessDocumentTestData.ARKIVMELDING_SBD, ServiceIdentifier.DPO);
        BrokerApiException forbidden = brokerApiException(403);
        doThrow(forbidden).when(altinnUploadService).send(message.getSbd());

        try (MockedStatic<Audit> audit = mockStatic(Audit.class)) {
            assertThatThrownBy(() -> target.send(message)).isSameAs(forbidden);

            audit.verify(() -> Audit.error(
                eq("Error sending message with messageId=%s to Altinn".formatted(message.getMessageId())),
                any(Marker.class),
                same(forbidden)));
            audit.verifyNoMoreInteractions();
        }
    }

    private static BrokerApiException brokerApiException(int status) {
        HttpStatusCode statusCode = HttpStatusCode.valueOf(status);
        return new BrokerApiException(ProblemDetailsParser.parse(
            "Broker api error: https://platform.altinn.example/broker/api/v1/filetransfer/ /broker/api/v1/filetransfer/",
            statusCode, new byte[0]), statusCode);
    }
}
