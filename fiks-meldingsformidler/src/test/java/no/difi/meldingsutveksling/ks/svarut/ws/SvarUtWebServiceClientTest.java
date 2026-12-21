package no.difi.meldingsutveksling.ks.svarut.ws;

import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.ks.svarut.SvarUtServiceException;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.move.common.io.pipe.Reject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SvarUtWebServiceClientTest {

    private static final String SENDER = "910075918";
    private static final String UNKNOWN_SENDER = "974760673";
    private static final String MESSAGE_ID = "e7e4f3c0-3b8a-4a8e-9b1d-3c2f1e0d9a8b";
    // SenderRef, som klienten kan ha skrevet med store bokstaver
    private static final String FORSENDELSES_ID = "5D2C8E4A-9F1B-4C3D-8E7F-6A5B4C3D2E1F";

    private FiksWebServiceMapper fiksMapper;
    private SvarUtInternalWebServiceClient internalClient;
    private SvarUtWebServiceClient client;

    @BeforeEach
    void setUp() {
        fiksMapper = mock(FiksWebServiceMapper.class);
        internalClient = mock(SvarUtInternalWebServiceClient.class);
        client = new SvarUtWebServiceClient(fiksMapper, mock(FiksWebServiceStatusMapper.class),
            new SvarUtInternalWebServiceClientHolder(Map.of(SENDER, internalClient)));
    }

    @Test
    void sendMessage_configuredSender_sendsWithTheirClient() throws Exception {
        SendForsendelseMedId forsendelse = new SendForsendelseMedId();
        when(fiksMapper.mapFrom(any(), any(), any())).thenReturn(forsendelse);
        when(internalClient.sendMessage(forsendelse)).thenReturn("forsendelse-id");

        assertThat(client.sendMessage(MESSAGE_ID, message(SENDER), mock(X509Certificate.class), mock(Reject.class)))
            .isEqualTo("forsendelse-id");
    }

    @Test
    void sendMessage_senderWithoutPaaVegneAv_interruptsQueueWithoutMappingOrSending() {
        // Et nytt forsøk feiler på samme måte til konfigurasjonen er rettet, så meldingen skal få status FEIL med en gang
        assertThatExceptionOfType(QueueInterruptException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(UNKNOWN_SENDER), mock(X509Certificate.class), mock(Reject.class)))
            .withMessageStartingWith("No SvarUt account for sender 974760673: add it under difi.move.fiks.ut.paa-vegne-av");
        verifyNoInteractions(fiksMapper, internalClient);
    }

    /**
     * Svaret på et tidligere forsøk gikk tapt etter at SvarUt tok imot forsendelsen. Meldingen er sendt.
     */
    @ParameterizedTest
    @EnumSource(value = ForsendelseStatus.class, names = {"MOTTATT", "AKSEPTERT", "LEST", "SENDT_PRINT"})
    void sendMessage_duplikatOfForsendelseForThisMessage_returnsItsId(ForsendelseStatus status) throws Exception {
        givenDuplikat();
        // SvarUt kan skrive id-en med små bokstaver
        when(internalClient.getForsendelseIds(MESSAGE_ID)).thenReturn(List.of("annen-forsendelse", FORSENDELSES_ID.toLowerCase()));
        when(internalClient.getForsendelseStatuser(Set.of(FORSENDELSES_ID.toLowerCase())))
            .thenReturn(List.of(status(FORSENDELSES_ID.toLowerCase(), status)));

        assertThat(client.sendMessage(FORSENDELSES_ID, message(SENDER), mock(X509Certificate.class), mock(Reject.class)))
            .isEqualTo(FORSENDELSES_ID.toLowerCase());
    }

    /**
     * Statuspollingen (DpfStatusStrategy) slår opp id-en slik statusoppslaget skriver den, uten å se bort fra store og
     * små bokstaver. Den lagres derfor slik statusoppslaget skriver den.
     */
    @Test
    void sendMessage_duplikatWithIdInDifferentCaseInTheLookups_returnsItAsInTheStatus() throws Exception {
        givenDuplikat();
        when(internalClient.getForsendelseIds(MESSAGE_ID)).thenReturn(List.of(FORSENDELSES_ID));
        when(internalClient.getForsendelseStatuser(Set.of(FORSENDELSES_ID)))
            .thenReturn(List.of(status(FORSENDELSES_ID.toLowerCase(), ForsendelseStatus.MOTTATT)));

        assertThat(client.sendMessage(FORSENDELSES_ID.toLowerCase(), message(SENDER), mock(X509Certificate.class), mock(Reject.class)))
            .isEqualTo(FORSENDELSES_ID.toLowerCase());
    }

    /**
     * Id-en kan tilhøre en annen melding, f.eks. fordi klienten har brukt samme SenderRef for flere meldinger.
     */
    @Test
    void sendMessage_duplikatOfForsendelseForAnotherMessage_interruptsQueue() throws Exception {
        givenDuplikat();
        when(internalClient.getForsendelseIds(MESSAGE_ID)).thenReturn(List.of("annen-forsendelse"));

        assertThatExceptionOfType(QueueInterruptException.class)
            .isThrownBy(() -> client.sendMessage(FORSENDELSES_ID, message(SENDER), mock(X509Certificate.class), mock(Reject.class)))
            .withMessageStartingWith("Duplikat - Forsendelsesid %s er allerede i bruk.".formatted(FORSENDELSES_ID))
            .withMessageEndingWith("forsendelsesid %s is already in use, and no forsendelse in SvarUt with eksternref=%s has this forsendelsesid"
                .formatted(FORSENDELSES_ID, MESSAGE_ID));
        verify(internalClient, never()).getForsendelseStatuser(any());
    }

    @ParameterizedTest
    @EnumSource(value = ForsendelseStatus.class, names = {"AVVIST", "IKKE_LEVERT"})
    void sendMessage_duplikatOfForsendelseNotReceived_interruptsQueue(ForsendelseStatus status) throws Exception {
        givenDuplikat();
        when(internalClient.getForsendelseIds(MESSAGE_ID)).thenReturn(List.of(FORSENDELSES_ID));
        when(internalClient.getForsendelseStatuser(Set.of(FORSENDELSES_ID))).thenReturn(List.of(status(FORSENDELSES_ID, status)));

        assertThatExceptionOfType(QueueInterruptException.class)
            .isThrownBy(() -> client.sendMessage(FORSENDELSES_ID, message(SENDER), mock(X509Certificate.class), mock(Reject.class)))
            .withMessageEndingWith("the forsendelse with eksternref=%s has status %s in SvarUt".formatted(MESSAGE_ID, status));
    }

    /**
     * Forsendelsen finnes, men SvarUt gir ingen kjent status for den. Meldingen forsøkes sendt på nytt i stedet for å
     * få status FEIL.
     */
    @Test
    void sendMessage_duplikatWithoutStatus_doesNotInterruptQueue() throws Exception {
        givenDuplikat();
        when(internalClient.getForsendelseIds(MESSAGE_ID)).thenReturn(List.of(FORSENDELSES_ID));
        when(internalClient.getForsendelseStatuser(Set.of(FORSENDELSES_ID)))
            .thenReturn(List.of(status("annen-forsendelse", ForsendelseStatus.LEST), status(FORSENDELSES_ID, null)));

        assertThatExceptionOfType(SvarUtServiceException.class)
            .isThrownBy(() -> client.sendMessage(FORSENDELSES_ID, message(SENDER), mock(X509Certificate.class), mock(Reject.class)))
            .withMessage("SvarUt reports forsendelsesid %s for messageId=%s as already in use, but gave no known status for it. Will retry."
                .formatted(FORSENDELSES_ID, MESSAGE_ID));
    }

    /**
     * Et oppslag som feiler, f.eks. fordi SvarUt ikke kan nås, skal ikke gi status FEIL. Meldingen forsøkes sendt på
     * nytt, og sjekkes da igjen.
     */
    @Test
    void sendMessage_duplikatAndLookupFails_doesNotInterruptQueue() throws Exception {
        givenDuplikat();
        when(internalClient.getForsendelseIds(MESSAGE_ID)).thenReturn(List.of(FORSENDELSES_ID));
        when(internalClient.getForsendelseStatuser(any())).thenThrow(new IllegalStateException("Read timed out"));

        assertThatThrownBy(() -> client.sendMessage(FORSENDELSES_ID, message(SENDER), mock(X509Certificate.class), mock(Reject.class)))
            .isNotInstanceOf(QueueInterruptException.class)
            .hasMessage("Read timed out");
    }

    /**
     * {@link SvarUtFaultInterceptor} gjør noen SOAP-faults om til {@link QueueInterruptException}. På et oppslag skal
     * det ikke gi status FEIL for en melding som kan være levert.
     */
    @Test
    void sendMessage_duplikatAndEksternrefLookupInterrupted_doesNotInterruptQueue() throws Exception {
        givenDuplikat();
        QueueInterruptException fault = new QueueInterruptException("Feil under lesing av forespørselen");
        when(internalClient.getForsendelseIds(MESSAGE_ID)).thenThrow(fault);

        assertThatExceptionOfType(SvarUtServiceException.class)
            .isThrownBy(() -> client.sendMessage(FORSENDELSES_ID, message(SENDER), mock(X509Certificate.class), mock(Reject.class)))
            .withMessage("SvarUt reports forsendelsesid %s for messageId=%s as already in use, but the lookup of it failed. Will retry."
                .formatted(FORSENDELSES_ID, MESSAGE_ID))
            .withCause(fault);
    }

    @Test
    void sendMessage_duplikatAndStatusLookupInterrupted_doesNotInterruptQueue() throws Exception {
        givenDuplikat();
        QueueInterruptException fault = new QueueInterruptException("Ugyldig innhold");
        when(internalClient.getForsendelseIds(MESSAGE_ID)).thenReturn(List.of(FORSENDELSES_ID));
        when(internalClient.getForsendelseStatuser(any())).thenThrow(fault);

        assertThatExceptionOfType(SvarUtServiceException.class)
            .isThrownBy(() -> client.sendMessage(FORSENDELSES_ID, message(SENDER), mock(X509Certificate.class), mock(Reject.class)))
            .withCause(fault);
    }

    @Test
    void getForsendelseStatuser_senderWithoutPaaVegneAv_doesNotInterruptQueue() {
        assertThatExceptionOfType(IllegalArgumentException.class)
            .isThrownBy(() -> client.getForsendelseStatuser(UNKNOWN_SENDER, Set.of("id")));
    }

    private void givenDuplikat() throws Exception {
        SendForsendelseMedId forsendelse = new SendForsendelseMedId();
        when(fiksMapper.mapFrom(any(), any(), any())).thenReturn(forsendelse);
        when(internalClient.sendMessage(forsendelse)).thenThrow(
            new DuplikatForsendelseException("Duplikat - Forsendelsesid %s er allerede i bruk.".formatted(FORSENDELSES_ID)));
    }

    private static StatusResult status(String forsendelsesId, ForsendelseStatus status) {
        return StatusResult.builder().withForsendelsesid(forsendelsesId).withForsendelseStatus(status).build();
    }

    private static NextMoveOutMessage message(String sender) {
        return new NextMoveOutMessage(MESSAGE_ID, MESSAGE_ID, "process", "987464291", sender, ServiceIdentifier.DPF,
            new StandardBusinessDocument());
    }
}
