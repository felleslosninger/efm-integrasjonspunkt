package no.difi.meldingsutveksling.nextmove;

import com.google.common.collect.Streams;
import lombok.extern.slf4j.Slf4j;
import no.difi.asic.SignatureMethod;
import no.difi.meldingsutveksling.api.AsicHandler;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageService;
import no.difi.meldingsutveksling.pipe.StrictPlumber;
import no.difi.meldingsutveksling.services.Adresseregister;
import no.difi.move.common.cert.KeystoreHelper;
import no.difi.move.common.dokumentpakking.CmsAlgorithm;
import no.difi.move.common.dokumentpakking.CreateAsice;
import no.difi.move.common.dokumentpakking.CreateCMSDocument;
import no.difi.move.common.dokumentpakking.CreateCMSEncryptedAsice;
import no.difi.move.common.dokumentpakking.domain.AsicEAttachable;
import no.difi.move.common.dokumentpakking.domain.Document;
import no.difi.move.common.io.OutputStreamResource;
import no.difi.move.common.io.pipe.Reject;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.jetbrains.annotations.NotNull;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.WritableResource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.stream.Stream;

import static no.difi.meldingsutveksling.ServiceIdentifier.DPE;

@Slf4j
@Component
public class AsicHandlerImpl implements AsicHandler {

    private final KeystoreHelper keystoreHelper;
    private final Adresseregister adresseregister;
    private final CreateCMSEncryptedAsice createCMSEncryptedAsice;
    private final ManifestFactory manifestFactory;
    private final NextMoveMessageService nextMoveMessageService;
    private final CreateAsice createAsice;
    private final CreateCMSDocument createCMSDocument;
    private final StrictPlumber strictPlumber;

    public AsicHandlerImpl(KeystoreHelper keystoreHelper,
                           Adresseregister adresseregister,
                           CreateCMSEncryptedAsice createCMSEncryptedAsice,
                           ManifestFactory manifestFactory,
                           @Lazy NextMoveMessageService nextMoveMessageService,
                           CreateAsice createAsice,
                           CreateCMSDocument createCMSDocument,
                           StrictPlumber strictPlumber) {
        this.keystoreHelper = keystoreHelper;
        this.adresseregister = adresseregister;
        this.createCMSEncryptedAsice = createCMSEncryptedAsice;
        this.manifestFactory = manifestFactory;
        this.nextMoveMessageService = nextMoveMessageService;
        this.createAsice = createAsice;
        this.createCMSDocument = createCMSDocument;
        this.strictPlumber = strictPlumber;
    }

    @Override
    public void createCmsEncryptedAsice(@NotNull NextMoveMessage msg, @NotNull WritableResource writableResource) {
        List<Document> documents = nextMoveMessageService.getDocuments(msg);
        createCMSEncryptedAsice.createCmsEncryptedAsice(getInputBuilder(msg, documents.getFirst())
            .documents(documents.stream())
            .certificate(getMottakerSertifikat(msg))
            .build(), writableResource);
    }

    @NotNull
    @Override
    public Resource createCmsEncryptedAsice(@NotNull NextMoveMessage msg, @NotNull Reject reject) {
        List<Document> documents = nextMoveMessageService.getDocuments(msg);
        return createCMSEncryptedAsice.createCmsEncryptedAsice(getInputBuilder(msg, documents.getFirst())
            .documents(documents.stream())
            .certificate(getMottakerSertifikat(msg))
            .build(), reject);
    }

    /**
     * Does what {@link CreateCMSEncryptedAsice} does, but in pipes from {@link StrictPlumber}: the attachments are read
     * while the asic is read, so they may fail halfway, and with the pipes CreateCMSEncryptedAsice uses, the asic would
     * then end where the attachments failed, as if it were whole. Here, reading it fails.
     */
    @NotNull
    @Override
    public Resource createCmsEncryptedAsice(@NotNull NextMoveMessage msg, @NotNull Document mainDocument, @NotNull Stream<Document> attachments, @NotNull X509Certificate certificate, @NotNull Reject reject) {
        CreateAsice.Input asicInput = CreateAsice.Input.builder()
            .manifest(manifestFactory.createManifest(msg, mainDocument))
            .documents(Streams.concat(Stream.of(mainDocument), attachments))
            .signatureMethod(SignatureMethod.CAdES)
            .signatureHelper(keystoreHelper.getSignatureHelper())
            .build();
        InputStream asic = strictPlumber.pipe("creating ASiC-E",
            output -> createAsice.createAsice(asicInput, new OutputStreamResource(output)),
            reject);
        InputStream encryptedAsic = strictPlumber.pipe("encrypting ASiC-E", asic,
            (input, output) -> createCMSDocument.encrypt(CreateCMSDocument.Input.builder()
                .resource(new InputStreamResource(input))
                .certificate(certificate)
                .keyEncryptionScheme(getKeyEncryptionScheme(msg))
                .build(), new OutputStreamResource(output)),
            reject);
        return new InputStreamResource(encryptedAsic);
    }

    private CreateCMSEncryptedAsice.Input.InputBuilder getInputBuilder(@NotNull NextMoveMessage msg, @NotNull AsicEAttachable mainDocument) {
        return CreateCMSEncryptedAsice.Input.builder()
            .manifest(manifestFactory.createManifest(msg, mainDocument))
            .signatureMethod(SignatureMethod.CAdES)
            .signatureHelper(keystoreHelper.getSignatureHelper())
            .keyEncryptionScheme(getKeyEncryptionScheme(msg));
    }

    private static AlgorithmIdentifier getKeyEncryptionScheme(NextMoveMessage msg) {
        return msg.getServiceIdentifier() == DPE ? null : CmsAlgorithm.RSAES_OAEP;
    }

    private X509Certificate getMottakerSertifikat(NextMoveMessage message) {
        return (X509Certificate) adresseregister.getReceiverCertificate(message);
    }
}
