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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class SvarUtServiceTest {

    private static final String MESSAGE_ID = "0b6bb8f1-5f3f-4d6b-9b0e-2b8a5d3c1e7a";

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
        given(message.getMessageId()).willReturn(MESSAGE_ID);
        given(message.getReceiverIdentifier()).willReturn("910076787");

        svarUtService = new SvarUtService(svarUtClient, new PromiseMaker(Runnable::run, transactionTemplateProvider),
            serviceRegistryLookup, forsendelseIdRepository);
    }

    /**
     * Med REST sendes ikke forsendelse-id-en til SvarUt. SvarUt gir forsendelsen en egen id, og det er den
     * statuspollingen må spørre etter.
     */
    @Test
    void send_savesForsendelseIdReturnedBySvarUt() {
        String svarUtForsendelseId = "5d2f8a0e-3c1b-4e7a-9f6d-8b4c2a1e0f93";
        given(svarUtClient.sendMessage(eq(MESSAGE_ID), any(), any(), any())).willReturn(svarUtForsendelseId);

        svarUtService.send(message);

        ForsendelseIdEntry saved = savedMapping();
        assertThat(saved.getMessageId()).isEqualTo(MESSAGE_ID);
        assertThat(saved.getForsendelseId()).isEqualTo(svarUtForsendelseId);
    }

    @ParameterizedTest
    @NullAndEmptySource
    void send_noForsendelseIdReturned_savesLocalForsendelseId(String returned) {
        given(svarUtClient.sendMessage(eq(MESSAGE_ID), any(), any(), any())).willReturn(returned);

        svarUtService.send(message);

        assertThat(savedMapping().getForsendelseId()).isEqualTo(MESSAGE_ID);
    }

    /**
     * Et tidligere forsøk lagret id-en, men feilet før status SENDT ble registrert. SvarUt svarer «Duplikat» på det nye
     * forsøket, og klienten returnerer samme id. Den skal ikke lagres på nytt, siden messageId er unik.
     */
    @Test
    void send_forsendelseIdAlreadySaved_doesNotSaveItAgain() {
        given(forsendelseIdRepository.findByMessageId(MESSAGE_ID)).willReturn(Optional.of(new ForsendelseIdEntry(MESSAGE_ID, MESSAGE_ID)));
        given(svarUtClient.sendMessage(eq(MESSAGE_ID), any(), any(), any())).willReturn(MESSAGE_ID);

        svarUtService.send(message);

        verify(forsendelseIdRepository, never()).save(any());
    }

    @Test
    void send_otherForsendelseIdAlreadySaved_updatesIt() {
        ForsendelseIdEntry existing = new ForsendelseIdEntry(MESSAGE_ID, "gammel-id");
        given(forsendelseIdRepository.findByMessageId(MESSAGE_ID)).willReturn(Optional.of(existing));
        given(svarUtClient.sendMessage(eq(MESSAGE_ID), any(), any(), any())).willReturn(MESSAGE_ID);

        svarUtService.send(message);

        assertThat(savedMapping()).isSameAs(existing);
        assertThat(existing.getForsendelseId()).isEqualTo(MESSAGE_ID);
    }

    /**
     * En permanent feil fra SvarUt skal nå {@code InternalQueue} som cause til {@link PromiseRuntimeException}, slik at
     * meldingen får status FEIL med en gang i stedet for å bli forsøkt sendt på nytt.
     */
    @Test
    void send_permanentErrorFromSvarUt_isCauseOfRejectedPromise() {
        QueueInterruptException rejected = new QueueInterruptException("SvarUt rejected the forsendelse: Status 400: invalid");
        given(svarUtClient.sendMessage(anyString(), any(), any(), any())).willThrow(rejected);

        assertThatExceptionOfType(PromiseRuntimeException.class)
            .isThrownBy(() -> svarUtService.send(message))
            .withCause(rejected);
        verifyNoInteractions(forsendelseIdRepository);
    }

    private ForsendelseIdEntry savedMapping() {
        ArgumentCaptor<ForsendelseIdEntry> captor = ArgumentCaptor.forClass(ForsendelseIdEntry.class);
        verify(forsendelseIdRepository).save(captor.capture());
        return captor.getValue();
    }
}
