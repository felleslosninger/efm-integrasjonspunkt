package no.difi.meldingsutveksling.altinnv3.dpo;

import lombok.RequiredArgsConstructor;
import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.UUIDGenerator;
import no.difi.meldingsutveksling.altinnv3.dpo.payload.ZipUtils;
import no.difi.meldingsutveksling.config.AltinnSystemUser;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.sbdh.SBDUtil;
import no.difi.meldingsutveksling.domain.sbdh.Scope;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.logging.Audit;
import no.difi.move.common.io.pipe.PromiseMaker;
import no.digdir.altinn3.broker.model.FileTransferInitalizeExt;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static java.util.Collections.emptyMap;

@Service
@ConditionalOnProperty(name = "difi.move.feature.enableDPO", havingValue = "true")
@RequiredArgsConstructor
public class AltinnDPOUploadService {

    private final BrokerApiClient brokerApiClient;
    private final PromiseMaker promiseMaker;
    private final ZipUtils zipUtils;
    private final IntegrasjonspunktProperties props;
    private static final String FILE_NAME = "sbd.zip";
    private static final String STATUS_MESSAGE_PROPERTY = "statusMessage";
    private final UUIDGenerator uuidGenerator;

    public void send(final StandardBusinessDocument sbd){
        send(sbd, null);
    }

    public void send(final StandardBusinessDocument sbd, Resource asic) {

        String sendersReference = getSendersReference(sbd);

        UploadRequest request = new UploadRequest(sendersReference, sbd, asic);
        FileTransferInitalizeExt fileTransferInitalizeExt = createFileTransferInitalizeExt(sbd, sendersReference);

        AltinnSystemUser systemUser = getAltinnSystemUserFromSenderOrgId(sbd.getSenderIdentifier().getIdentifier());

        try {
            promiseMaker.promise(reject -> {
                InputStreamResource altinnZip = zipUtils.getAltinnZip(request, reject);
                try {
                    brokerApiClient.send(systemUser, fileTransferInitalizeExt, altinnZip.getInputStream().readAllBytes());
                } catch (IOException e) {
                    throw new BrokerApiException("Failed when trying to send DPO message with conversationId %s".formatted(sbd.getConversationId()), e);
                }
                return null;
            }).await();
        } catch (Exception e) {
            auditError(request, e);
            throw e;
        }

    }

    /**
     * Finner systembrukeren det skal sendes med for avsenderen: egen systembruker, ellers en av reportees.
     *
     * @param senderOrgId avsender med ICD-prefiks, f.eks. {@code 0192:123456789}
     */
    public Optional<AltinnSystemUser> findSystemUser(String senderOrgId) {
        AltinnSystemUser systemUser = props.getDpo().getSystemUser();
        if (systemUser.getOrgId().equals(senderOrgId)) {
            return Optional.of(systemUser);
        }
        return props.getDpo().getReportees().stream()
            .filter(s -> s.getOrgId().equals(senderOrgId))
            .findFirst();
    }

    private AltinnSystemUser getAltinnSystemUserFromSenderOrgId(String senderOrgId) {
        // Et nytt forsøk feiler på samme måte til konfigurasjonen er rettet, så meldingen skal ikke ligge i køen
        return findSystemUser(senderOrgId)
            .orElseThrow(() -> new QueueInterruptException("Sender %s fra SBD matcher ikke konfigurerte systembrukere (difi.move.dpo.systemUser eller difi.move.dpo.reportees)".formatted(senderOrgId)));
    }

    private FileTransferInitalizeExt createFileTransferInitalizeExt(final StandardBusinessDocument sbd, String sendersReference) {
        FileTransferInitalizeExt fileTransferInitalizeExt = new FileTransferInitalizeExt();

        fileTransferInitalizeExt.setRecipients(List.of(sbd.getReceiverIdentifier().getIdentifier()));
        fileTransferInitalizeExt.setFileName(FILE_NAME);
        fileTransferInitalizeExt.setResourceId(props.getDpo().getResource());
        fileTransferInitalizeExt.setSender(sbd.getSenderIdentifier().getIdentifier());
        fileTransferInitalizeExt.setSendersFileTransferReference(sendersReference);
        fileTransferInitalizeExt.setPropertyList(getPropertyList(sbd));

        return fileTransferInitalizeExt;
    }

    /**
     * Altinn skiller statusmeldinger (kvitteringer) fra vanlige meldinger på propertyList.statusMessage.
     */
    private Map<String, String> getPropertyList(StandardBusinessDocument sbd) {
        if (SBDUtil.isReceipt(sbd) || SBDUtil.isStatus(sbd)) {
            return Map.of(STATUS_MESSAGE_PROPERTY, "true");
        }
        return emptyMap();
    }

    private String getSendersReference(StandardBusinessDocument sbd) {
        Optional<Scope> mcScope = SBDUtil.getOptionalMessageChannel(sbd);
        if (mcScope.isPresent() &&
            (SBDUtil.isStatus(sbd) || SBDUtil.isReceipt(sbd)) &&
            (isNullOrEmpty(props.getDpo().getMessageChannel()) ||
                !mcScope.get().getIdentifier().equals(props.getDpo().getMessageChannel()))) {
            return mcScope.get().getIdentifier();
        }
        return uuidGenerator.generate();
    }

    private void auditError(UploadRequest request, Exception e) {
        Audit.error("Message failed to upload to altinn", request.getMarkers(), e);
    }

    private boolean isNullOrEmpty(String s) {
        return s == null || s.isEmpty();
    }

}
