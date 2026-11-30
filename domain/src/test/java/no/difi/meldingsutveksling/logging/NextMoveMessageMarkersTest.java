package no.difi.meldingsutveksling.logging;

import net.logstash.logback.marker.Markers;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.domain.ICD;
import no.difi.meldingsutveksling.domain.Iso6523;
import no.difi.meldingsutveksling.domain.sbdh.BusinessScope;
import no.difi.meldingsutveksling.domain.sbdh.DocumentIdentification;
import no.difi.meldingsutveksling.domain.sbdh.Scope;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocumentHeader;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.move.common.IdentifierHasher;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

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
        StandardBusinessDocument sbd = new StandardBusinessDocument()
                .setStandardBusinessDocumentHeader(new StandardBusinessDocumentHeader()
                        .setBusinessScope(new BusinessScope()
                                .addScope(new Scope()
                                        .setIdentifier("urn:no:difi:profile:digitalpost:info:ver1.0")
                                        .setInstanceIdentifier("37efbd4c-413d-4e2c-bbc5-257ef4a65a45")
                                        .setType("ConversationId")
                                )
                        )
                        .setDocumentIdentification(new DocumentIdentification()
                                .setInstanceIdentifier("ff88849c-e281-4809-8555-7cd54952b916")
                                .setStandard("urn:no:difi:digitalpost:xsd:fysisk::print")
                                .setType("print")
                                .setTypeVersion("1.0")
                        )
                        .setHeaderVersion("1.0")
                )
                .setSenderIdentifier(Iso6523.of(ICD.NO_ORG, ORGNR));
        NextMoveOutMessage message = new NextMoveOutMessage(sbd.getConversationId(), sbd.getMessageId(),
                sbd.getProcess(), null, ORGNR, ServiceIdentifier.DPI, sbd);

        assertThat(message.getReceiver()).isNull();
        assertThat(NextMoveMessageMarkers.markerFrom(message).toString())
                .contains(ORGNR)
                .contains("receiver=null");
    }
}
