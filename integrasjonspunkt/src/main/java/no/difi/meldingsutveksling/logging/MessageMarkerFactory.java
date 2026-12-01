package no.difi.meldingsutveksling.logging;

import net.logstash.logback.marker.LogstashMarker;
import net.logstash.logback.marker.Markers;
import no.difi.meldingsutveksling.domain.PartnerIdentifier;
import no.difi.meldingsutveksling.domain.sbdh.SBDUtil;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import org.apache.commons.io.FileUtils;

import java.util.UUID;

import static no.difi.meldingsutveksling.logging.MarkerFactory.*;
import static no.difi.meldingsutveksling.logging.NextMoveMessageMarkers.documentTypeMarker;
import static no.difi.meldingsutveksling.logging.NextMoveMessageMarkers.processMarker;

/**
 * Example usage: import static
 * no.difi.meldingsutveksling.logging.ConversationIdMarkerFactory.markerFrom;
 * <p/>
 * ...
 * <p/>
 * log.error(markerFrom(message), "putting message");
 */
public class MessageMarkerFactory {

    private static final String PAYLOAD_SIZE = "payload-size";

    private MessageMarkerFactory() {
    }

    /**
     * Marker used to log payload size of the message.
     *
     * @param bytes of the payload
     * @return marker containing the size of the payload
     */
    public static LogstashMarker payloadSizeMarker(byte[] bytes) {
        return Markers.append(PAYLOAD_SIZE, FileUtils.byteCountToDisplaySize(bytes.length));
    }

    /**
     * Creates LogstashMarker with conversation id from the
     * StandardBusinessDocument that will appear in the logs when used.
     *
     * @param sbd StandardBusinessDocument
     * @return LogstashMarker
     */
    public static LogstashMarker markerFrom(StandardBusinessDocument sbd) {
        LogstashMarker conversationIdMarker = conversationIdMarker(sbd.getConversationId());
        LogstashMarker messageIdMarker = messageIdMarker(sbd.getMessageId());
        LogstashMarker messageTypeMarker = MarkerFactory.messageTypeMarker(sbd.getType());
        LogstashMarker journalPostIdMarker = journalPostIdMarker(SBDUtil.getJournalPostId(sbd));
        PartnerIdentifier sender = sbd.getSenderIdentifier();
        PartnerIdentifier receiver = sbd.getReceiverIdentifier();
        LogstashMarker senderMarker = NextMoveMessageMarkers.senderMarker(sender != null ? sender.getIdentifier() : null);
        LogstashMarker senderIdentifierMarker = senderMarker(sender != null ? sender.getPrimaryIdentifier() : null);
        // Receiver is null for DPI print, where the address is in the business message instead of the SBD header.
        LogstashMarker receiverMarker = NextMoveMessageMarkers.receiverMarker(receiver != null ? receiver.getIdentifier() : null);
        LogstashMarker receiverIdentifierMarker = receiverMarker(receiver != null ? receiver.getPrimaryIdentifier() : null);
        LogstashMarker documentTypeMarker = documentTypeMarker(sbd.getDocumentType());
        LogstashMarker processMarker = processMarker(sbd.getProcess());
        return conversationIdMarker.and(messageTypeMarker)
                .and(messageIdMarker)
                .and(journalPostIdMarker)
                .and(senderMarker)
                .and(senderIdentifierMarker)
                .and(receiverMarker)
                .and(receiverIdentifierMarker)
                .and(documentTypeMarker)
                .and(processMarker);
    }

    public static LogstashMarker markerFrom(String fieldName, UUID reference) {
        return Markers.append(fieldName, reference);
    }
}
