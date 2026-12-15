package no.difi.meldingsutveksling.ks.svarut.ws;

import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.move.common.io.pipe.Reject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.cert.X509Certificate;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SvarUtWebServiceClientTest {

    private static final String SENDER = "910075918";
    private static final String UNKNOWN_SENDER = "974760673";
    private static final String MESSAGE_ID = "e7e4f3c0-3b8a-4a8e-9b1d-3c2f1e0d9a8b";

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
        when(fiksMapper.mapFrom(any(), any(), any(), any())).thenReturn(forsendelse);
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

    @Test
    void getForsendelseStatuser_senderWithoutPaaVegneAv_doesNotInterruptQueue() {
        assertThatExceptionOfType(IllegalArgumentException.class)
            .isThrownBy(() -> client.getForsendelseStatuser(UNKNOWN_SENDER, Set.of("id")));
    }

    private static NextMoveOutMessage message(String sender) {
        return new NextMoveOutMessage(MESSAGE_ID, MESSAGE_ID, "process", "987464291", sender, ServiceIdentifier.DPF,
            new StandardBusinessDocument());
    }
}
