package no.difi.meldingsutveksling.logging;

import net.logstash.logback.marker.Markers;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.domain.ICD;
import no.difi.meldingsutveksling.domain.Iso6523;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.move.common.IdentifierHasher;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NextMoveMessageMarkersTest {

    private static final String PERSONNR = "01017012345";
    private static final String ORGNR = "910077473";

    @Test
    void senderMarker_hashesPersonnr() {
        assertThat(NextMoveMessageMarkers.senderMarker(PERSONNR))
                .isEqualTo(Markers.append("sender", IdentifierHasher.hashIfPersonnr(PERSONNR)))
                .isNotEqualTo(Markers.append("sender", PERSONNR));
    }

    @Test
    void senderMarker_keepsOrgnrInClearText() {
        assertThat(NextMoveMessageMarkers.senderMarker(ORGNR))
                .isEqualTo(Markers.append("sender", ORGNR));
    }

    @Test
    void senderMarker_handlesNull() {
        assertThat(NextMoveMessageMarkers.senderMarker(null))
                .isEqualTo(Markers.append("sender", null));
    }

    @Test
    void senderAndReceiverMarker_givesSameValueForSamePersonnr() {
        String hashed = IdentifierHasher.hashIfPersonnr(PERSONNR);

        assertThat(NextMoveMessageMarkers.senderMarker(PERSONNR))
                .isEqualTo(Markers.append("sender", hashed));
        assertThat(NextMoveMessageMarkers.receiverMarker(PERSONNR))
                .isEqualTo(Markers.append("receiver", hashed));
    }

    /**
     * DPI print messages have no receiver in the SBD header.
     */
    @Test
    void markerFrom_handlesMissingReceiver() {
        Iso6523 sender = Iso6523.of(ICD.NO_ORG, ORGNR);
        NextMoveOutMessage message = mock(NextMoveOutMessage.class);
        when(message.getSender()).thenReturn(sender);
        when(message.getServiceIdentifier()).thenReturn(ServiceIdentifier.DPI);
        when(message.getSbd()).thenReturn(mock(StandardBusinessDocument.class));

        assertThat(NextMoveMessageMarkers.markerFrom(message).toString())
                .contains(ORGNR)
                .contains("receiver=null");
    }
}
