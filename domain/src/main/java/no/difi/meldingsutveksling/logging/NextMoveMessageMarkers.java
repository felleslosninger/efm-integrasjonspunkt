package no.difi.meldingsutveksling.logging;

import com.google.common.base.Strings;
import net.logstash.logback.marker.LogstashMarker;
import net.logstash.logback.marker.Markers;
import no.difi.meldingsutveksling.domain.PartnerIdentifier;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.nextmove.NextMoveMessage;
import no.difi.move.common.IdentifierHasher;

import java.util.Objects;

public class NextMoveMessageMarkers {

    private NextMoveMessageMarkers() {
    }

    public static LogstashMarker markerFrom(NextMoveMessage message) {
        final LogstashMarker conversationIdMarker = MarkerFactory.conversationIdMarker(message.getConversationId());
        final LogstashMarker messageIdMarker = MarkerFactory.messageIdMarker(message.getMessageId());
        final StandardBusinessDocument sbd = message.getSbd();
        final LogstashMarker senderMarker = senderMarker(identifierOf(sbd == null ? null : message.getSender()));
        final LogstashMarker senderIdentifierMarker = MarkerFactory.senderMarker(message.getSenderIdentifier());
        // Receiver is missing for DPI print without receiver identifier
        final LogstashMarker receiverMarker = receiverMarker(identifierOf(sbd == null ? null : message.getReceiver()));
        final LogstashMarker receiverIdentifierMarker = MarkerFactory.receiverMarker(message.getReceiverIdentifier());
        final LogstashMarker messagetypeIdMarker = MarkerFactory.messageTypeMarker(Objects.toString(message.getServiceIdentifier(), null));
        final LogstashMarker processMarker = processMarker(sbd == null ? null : sbd.getProcess());
        final LogstashMarker documentTypeMarker = documentTypeMarker(sbd == null ? null : sbd.getDocumentType());
        return conversationIdMarker.and(messageIdMarker)
                .and(senderMarker)
                .and(senderIdentifierMarker)
                .and(receiverMarker)
                .and(receiverIdentifierMarker)
                .and(messagetypeIdMarker)
                .and(processMarker)
                .and(documentTypeMarker);
    }

    private static String identifierOf(PartnerIdentifier partnerIdentifier) {
        return partnerIdentifier == null ? null : partnerIdentifier.getIdentifier();
    }

    public static LogstashMarker senderMarker(String sender) {
        return Markers.append("sender", Strings.isNullOrEmpty(sender) ? sender : IdentifierHasher.hashIfPersonnr(sender));
    }

    public static LogstashMarker receiverMarker(String receiver) {
        return Markers.append("receiver", Strings.isNullOrEmpty(receiver) ? receiver : IdentifierHasher.hashIfPersonnr(receiver));
    }

    public static LogstashMarker receiverOrgnrMarker(String receiverOrgnr) {
        return Markers.append("receiver_org_number", Strings.isNullOrEmpty(receiverOrgnr) ? receiverOrgnr : IdentifierHasher.hashIfPersonnr(receiverOrgnr));
    }

    public static LogstashMarker processMarker(String processIdentifier) {
        return Markers.append("process_identifier", processIdentifier);
    }

    public static LogstashMarker documentTypeMarker(String documentIdentifier) {
        return Markers.append("documenttype_identifier", documentIdentifier);
    }

}
