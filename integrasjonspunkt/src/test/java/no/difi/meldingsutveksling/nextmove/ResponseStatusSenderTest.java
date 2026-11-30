package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;

import java.util.EnumSet;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class ResponseStatusSenderTest {

    private final ResponseStatusSenderProxy proxy = mock(ResponseStatusSenderProxy.class);
    private final StandardBusinessDocument sbd = new StandardBusinessDocument();
    private IntegrasjonspunktProperties props;

    @BeforeEach
    void setUp() {
        props = new IntegrasjonspunktProperties();
        props.setNextmove(new IntegrasjonspunktProperties.NextMove());
        props.getNextmove().setStatusServices(EnumSet.of(ServiceIdentifier.DPO));
    }

    @Test
    void sendsStatusThroughExecutorWhenServiceHasStatusEnabled() {
        TaskExecutor executor = spy(new SyncTaskExecutor());

        new ResponseStatusSender(proxy, props, executor).queue(sbd, ServiceIdentifier.DPO, ReceiptStatus.LEVERT);

        verify(executor).execute(any(Runnable.class));
        verify(proxy).queue(sbd, ServiceIdentifier.DPO, ReceiptStatus.LEVERT);
    }

    @Test
    void doesNothingWhenServiceHasStatusDisabled() {
        TaskExecutor executor = mock(TaskExecutor.class);

        new ResponseStatusSender(proxy, props, executor).queue(sbd, ServiceIdentifier.DPV, ReceiptStatus.LEVERT);

        verifyNoInteractions(executor, proxy);
    }

    @Test
    void failureWhenSendingIsLoggedAndNotPropagated() {
        doThrow(new IllegalStateException("queue down")).when(proxy).queue(sbd, ServiceIdentifier.DPO, ReceiptStatus.MOTTATT);
        ResponseStatusSender sender = new ResponseStatusSender(proxy, props, new SyncTaskExecutor());

        assertThatCode(() -> sender.queue(sbd, ServiceIdentifier.DPO, ReceiptStatus.MOTTATT)).doesNotThrowAnyException();
    }

    @Test
    void failureForMessageWithHeaderIsLoggedAndNotPropagated() {
        StandardBusinessDocument sbdWithHeader = StandardBusinessDocumentTestData.ARKIVMELDING_SBD;
        doThrow(new IllegalStateException("queue down")).when(proxy).queue(sbdWithHeader, ServiceIdentifier.DPO, ReceiptStatus.LEVERT);
        ResponseStatusSender sender = new ResponseStatusSender(proxy, props, new SyncTaskExecutor());

        assertThatCode(() -> sender.queue(sbdWithHeader, ServiceIdentifier.DPO, ReceiptStatus.LEVERT)).doesNotThrowAnyException();
    }

    @Test
    void rejectedTaskIsLoggedAndNotPropagated() {
        TaskExecutor executor = mock(TaskExecutor.class);
        doThrow(new TaskRejectedException("shutting down")).when(executor).execute(any(Runnable.class));
        ResponseStatusSender sender = new ResponseStatusSender(proxy, props, executor);

        assertThatCode(() -> sender.queue(sbd, ServiceIdentifier.DPO, ReceiptStatus.MOTTATT)).doesNotThrowAnyException();
        verifyNoInteractions(proxy);
    }
}
