package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.altinnv3.dpo.AltinnDPOUploadService;
import no.difi.meldingsutveksling.altinnv3.dpo.MessageChannelRepository;
import no.difi.meldingsutveksling.api.AsicHandler;
import no.difi.move.common.io.pipe.PromiseMaker;
import no.difi.move.common.io.pipe.PromiseRuntimeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;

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
}
