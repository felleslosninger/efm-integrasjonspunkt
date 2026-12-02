package no.difi.meldingsutveksling.ks.svarut;

import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.meldingsutveksling.serviceregistry.ServiceRegistryLookup;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.ServiceRecord;
import no.difi.move.common.io.pipe.PromiseMaker;
import no.difi.move.common.io.pipe.PromiseRuntimeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * En permanent feil fra SvarUt skal nå {@code InternalQueue} som cause til {@link PromiseRuntimeException}, slik at
 * meldingen får status FEIL med en gang i stedet for å bli forsøkt sendt på nytt.
 */
@ExtendWith(MockitoExtension.class)
class SvarUtServiceTest {

    @Mock private SvarUtClient svarUtClient;
    @Mock private ServiceRegistryLookup serviceRegistryLookup;
    @Mock private ForsendelseIdRepository forsendelseIdRepository;
    @Mock private ObjectProvider<TransactionTemplate> transactionTemplateProvider;
    @Mock private TransactionTemplate transactionTemplate;
    @Mock(answer = Answers.RETURNS_DEEP_STUBS) private NextMoveOutMessage message;

    private SvarUtService svarUtService;

    @BeforeEach
    void setUp() throws Exception {
        given(transactionTemplateProvider.getIfAvailable()).willReturn(transactionTemplate);
        given(transactionTemplate.execute(any())).willAnswer(i -> i.getArgument(0, TransactionCallback.class).doInTransaction(null));
        String pem = new ClassPathResource("difi-cert-test.pem").getContentAsString(StandardCharsets.UTF_8);
        given(serviceRegistryLookup.getServiceRecord(any(), any()))
            .willReturn(new ServiceRecord(ServiceIdentifier.DPF, "910076787", pem, "http://localhost"));
        given(message.getMessageId()).willReturn("0b6bb8f1-5f3f-4d6b-9b0e-2b8a5d3c1e7a");
        given(message.getReceiverIdentifier()).willReturn("910076787");

        svarUtService = new SvarUtService(svarUtClient, new PromiseMaker(Runnable::run, transactionTemplateProvider),
            serviceRegistryLookup, forsendelseIdRepository);
    }

    @Test
    void send_permanentErrorFromSvarUt_isCauseOfRejectedPromise() {
        QueueInterruptException rejected = new QueueInterruptException("SvarUt rejected the forsendelse: Status 400: invalid");
        given(svarUtClient.sendMessage(anyString(), any(), any(), any())).willThrow(rejected);

        assertThatExceptionOfType(PromiseRuntimeException.class)
            .isThrownBy(() -> svarUtService.send(message))
            .withCause(rejected);
        verifyNoInteractions(forsendelseIdRepository);
    }
}
