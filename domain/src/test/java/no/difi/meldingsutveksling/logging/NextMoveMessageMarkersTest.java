package no.difi.meldingsutveksling.logging;

import net.logstash.logback.marker.LogstashMarker;
import net.logstash.logback.marker.Markers;
import net.logstash.logback.marker.SingleFieldAppendingMarker;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.domain.PartnerIdentifier;
import no.difi.meldingsutveksling.domain.sbdh.BusinessScope;
import no.difi.meldingsutveksling.domain.sbdh.DocumentIdentification;
import no.difi.meldingsutveksling.domain.sbdh.Scope;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocumentHeader;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.move.common.IdentifierHasher;
import org.junit.jupiter.api.Test;
import org.slf4j.Marker;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NextMoveMessageMarkersTest {

    private static final String PERSONNR = "01017012345";
    private static final String ORGNR = "910077473";
    private static final String PROCESS = "urn:no:difi:profile:digitalpost:info:ver1.0";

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
    void markerFrom_handlesMessageWithoutReceiver() {
        // DPI print may be sent without receiver identifier
        NextMoveOutMessage message = new NextMoveOutMessage("conversation-id", "message-id", PROCESS,
                null, ORGNR, ServiceIdentifier.DPI, sbdWithoutReceiver());

        assertThat(message.getReceiver()).isNull();
        assertThat(fields(NextMoveMessageMarkers.markerFrom(message)))
                .contains(Markers.append("receiver", null), Markers.append("sender", "0192:" + ORGNR));
    }

    @Test
    void senderAndReceiverMarker_givesSameValueForSamePersonnr() {
        String hashed = IdentifierHasher.hashIfPersonnr(PERSONNR);

        assertThat(NextMoveMessageMarkers.senderMarker(PERSONNR))
                .isEqualTo(Markers.append("sender", hashed));
        assertThat(NextMoveMessageMarkers.receiverMarker(PERSONNR))
                .isEqualTo(Markers.append("receiver", hashed));
    }

    private static StandardBusinessDocument sbdWithoutReceiver() {
        return new StandardBusinessDocument()
                .setStandardBusinessDocumentHeader(new StandardBusinessDocumentHeader()
                        .setBusinessScope(new BusinessScope()
                                .addScope(new Scope()
                                        .setIdentifier(PROCESS)
                                        .setInstanceIdentifier("37efbd4c-413d-4e2c-bbc5-257ef4a65a45")
                                        .setType("ConversationId")))
                        .setDocumentIdentification(new DocumentIdentification()
                                .setInstanceIdentifier("ff88849c-e281-4809-8555-7cd54952b916")
                                .setStandard("urn:no:difi:digitalpost:xsd:fysisk::print")
                                .setType("print")
                                .setTypeVersion("1.0"))
                        .setHeaderVersion("1.0"))
                .setSenderIdentifier(PartnerIdentifier.parse(ORGNR));
    }

    private static List<Marker> fields(LogstashMarker marker) {
        List<Marker> fields = new ArrayList<>();
        collect(marker, fields);
        return fields;
    }

    private static void collect(Marker marker, List<Marker> fields) {
        if (marker instanceof SingleFieldAppendingMarker) {
            fields.add(marker);
        }
        for (Iterator<Marker> it = marker.iterator(); it.hasNext(); ) {
            collect(it.next(), fields);
        }
    }
}
