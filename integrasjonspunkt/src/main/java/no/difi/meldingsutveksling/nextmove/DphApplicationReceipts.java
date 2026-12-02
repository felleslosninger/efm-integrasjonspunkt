package no.difi.meldingsutveksling.nextmove;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.NhnIdentifier;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.dph.client.DphException;
import no.difi.meldingsutveksling.dph.client.domain.BusinessDocumentResponse;
import no.difi.meldingsutveksling.nhn.adapter.model.IncomingMessage;
import no.difi.meldingsutveksling.sbd.SBDFactory;
import no.ks.fiks.hdir.FeilmeldingForApplikasjonskvittering;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Optional;

/**
 * Creates the automatic ApplicationReceipts that answer received or rejected DPH messages. An ApplicationReceipt is
 * never answered with another ApplicationReceipt, to avoid loops between the parties.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "difi.move.feature.enableDPH", havingValue = "true")
@RequiredArgsConstructor
public class DphApplicationReceipts {

    static final String EXPIRED_TEXT = "Meldingen var utløpt da den ble mottatt, og er ikke levert til mottakers fagsystem";

    private final SBDFactory sbdFactory;
    private final IntegrasjonspunktProperties properties;

    /**
     * Whether the message is an ApplicationReceipt, according to MSH or to its business document.
     */
    static boolean isApplicationReceipt(IncomingMessage incomingMessage, BusinessDocumentResponse response) {
        return incomingMessage.isAppRec()
            || response != null && response.getSbd() != null
            && BusinessMessageType.DIALOGMELDING_KVITTERING.getType().equalsIgnoreCase(typeOf(response.getSbd()));
    }

    /**
     * The business document of a message may lack its type.
     */
    private static String typeOf(StandardBusinessDocument sbd) {
        try {
            return sbd.getType();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * @return the ApplicationReceipt to send for a received message, if any
     */
    DialogmeldingKvitteringMessage forReceived(IncomingMessage incomingMessage, boolean isApplicationReceipt, boolean expired) {
        if (isApplicationReceipt) {
            return null;
        }
        if (expired) {
            // The message never reaches the fagsystem, so the sender would get no ApplicationReceipt from it
            log.warn("DPH message had expired when it was received, and is rejected: incomingMessage = {}", incomingMessage);
            return new DialogmeldingKvitteringMessage()
                .setRelatedToMessageId(incomingMessage.getId())
                .setStatus(DialogmeldingKvitteringStatus.REJECTED)
                .addMessage(new KvitteringStatusMessage()
                    .setCode(FeilmeldingForApplikasjonskvittering.ANNEN_FEIL.getVerdi())
                    .setText(EXPIRED_TEXT));
        }
        if (!properties.getFeature().isEnableReceipts()) {
            log.info("Sending automatic ApplicationReceipt since difi.move.feature.enable-receipts=false");
            return new DialogmeldingKvitteringMessage()
                .setRelatedToMessageId(incomingMessage.getId())
                .setStatus(DialogmeldingKvitteringStatus.OK);
        }
        return null;
    }

    /**
     * @return the ApplicationReceipt that rejects the message, or nothing if the message is an ApplicationReceipt
     */
    DialogmeldingKvitteringMessage forRejected(IncomingMessage incomingMessage, boolean isApplicationReceipt, KvitteringStatusMessage error) {
        if (isApplicationReceipt) {
            log.warn("Not sending ApplicationReceipt in response to rejected ApplicationReceipt: incomingMessage = {}, error = {}", incomingMessage, error);
            return null;
        }

        DialogmeldingKvitteringMessage message = new DialogmeldingKvitteringMessage()
            .setRelatedToMessageId(incomingMessage.getId())
            .setStatus(DialogmeldingKvitteringStatus.REJECTED)
            .addMessage(error);
        log.warn("Sending automatic ApplicationReceipt for rejected incomingMessage = {}: {}", incomingMessage, message);
        return message;
    }

    /**
     * @return why the message is rejected, as told to the sender
     */
    static KvitteringStatusMessage rejectionError(IncomingMessage incomingMessage, Exception e) {
        log.warn("DPH message is invalid, and is rejected: incomingMessage = {}", incomingMessage, e);
        // The adapter only tells the name of the error code, never content from the message
        DphException fault = DphFaults.findFault(e);
        Optional<FeilmeldingForApplikasjonskvittering> known = Arrays.stream(FeilmeldingForApplikasjonskvittering.values())
            .filter(error -> error.getVerdi().equals(fault.getErrorCode()))
            .findFirst();
        if (known.isEmpty()) {
            log.warn("DPH - Unknown error code {} for the ApplicationReceipt, {} is used instead: incomingMessage = {}",
                fault.getErrorCode(), FeilmeldingForApplikasjonskvittering.ANNEN_FEIL.getVerdi(), incomingMessage);
        }
        FeilmeldingForApplikasjonskvittering error = known.orElse(FeilmeldingForApplikasjonskvittering.ANNEN_FEIL);
        return new KvitteringStatusMessage()
            .setCode(error.getVerdi())
            .setText(known.isPresent() && fault.getMessage() != null ? fault.getMessage() : error.getNavn());
    }

    /**
     * @return the business document of the pending ApplicationReceipt of the message, from the receiver to the sender
     */
    StandardBusinessDocument createSbd(DphHandledMessage handled) {
        return sbdFactory.createNextMoveSBD(
            NhnIdentifier.herId(handled.herId),
            NhnIdentifier.herId(handled.message.getSenderHerId()),
            handled.message.getBusinessDocumentId(),
            null,
            properties.getDph().getReceiptProcess(),
            properties.getDph().getReceiptDocumentType(),
            handled.pendingApplicationReceipt
        );
    }
}
