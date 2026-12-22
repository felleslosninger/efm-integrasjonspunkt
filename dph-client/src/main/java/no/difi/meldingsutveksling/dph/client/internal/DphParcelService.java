package no.difi.meldingsutveksling.dph.client.internal;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.util.X509CertChainUtils;
import lombok.RequiredArgsConstructor;
import no.difi.asic.SignatureMethod;
import no.difi.asic.SignerCertificateValidator;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.dph.client.DigdirBusinessCertificateSupplier;
import no.difi.meldingsutveksling.dph.client.DphException;
import no.difi.move.common.cert.KeystoreHelper;
import no.difi.move.common.dokumentpakking.AsicParser;
import no.difi.move.common.dokumentpakking.CmsAlgorithm;
import no.difi.move.common.dokumentpakking.CreateCMSEncryptedAsice;
import no.difi.move.common.dokumentpakking.CreateSignedJWT;
import no.difi.move.common.dokumentpakking.DecryptCMSDocument;
import no.difi.move.common.dokumentpakking.JsonWebEncryption;
import no.difi.move.common.dokumentpakking.VerifyJWT;
import no.difi.move.common.dokumentpakking.domain.AsicEAttachable;
import no.difi.move.common.io.InMemoryWithTempFileFallbackResource;
import no.difi.move.common.io.InMemoryWithTempFileFallbackResourceFactory;
import no.difi.move.common.io.ResourceUtils;
import no.ks.fiks.hdir.FeilmeldingForApplikasjonskvittering;
import org.bouncycastle.cms.CMSAlgorithm;
import org.springframework.core.io.Resource;
import org.springframework.http.codec.multipart.Part;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.text.ParseException;
import java.util.List;
import java.util.stream.Stream;

@RequiredArgsConstructor
public class DphParcelService {

    private final VerifyJWT verifyJWT;
    private final ObjectMapper objectMapper;
    private final KeystoreHelper keystoreHelper;
    private final CreateCMSEncryptedAsice createCmsEncryptedAsice;
    private final DigdirBusinessCertificateSupplier digdirBusinessCertificateSupplier;
    private final InMemoryWithTempFileFallbackResourceFactory resourceFactory;
    private final DecryptCMSDocument decryptCMSDocument;
    private final AsicParser asicParser;

    public String toJSON(StandardBusinessDocument sbd) {
        try {
            return objectMapper.writeValueAsString(sbd);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Serializing SBD to JSON failed", e);
        }
    }

    public StandardBusinessDocument toSBD(String json) {
        try {
            return objectMapper.readValue(json, StandardBusinessDocument.class);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Deserializing from JSON to SBD failed", e);
        }
    }

    public String signAndEncrypt(String payload) {
        String signed = CreateSignedJWT.createSignedJWT(CreateSignedJWT.Input.builder()
            .payload(payload)
            .privateKey(keystoreHelper.loadPrivateKey())
            .algorithm(JWSAlgorithm.PS256)
            .certificate(keystoreHelper.getX509Certificate())
            .build());
        return JsonWebEncryption.encrypt(signed, digdirBusinessCertificateSupplier.get());
    }

    public JWSObject decryptAndVerify(String jweToken) {
        return verify(decrypt(jweToken));
    }

    /**
     * Verifies a business document from the adapter, which signs it with the business certificate of DigDir that the
     * integrasjonspunkt encrypts to. A valid signature by anyone else is rejected too.
     */
    public JWSObject verify(String signed) {
        JWSObject jws;
        try {
            jws = verifyJWT.verify(signed);
        } catch (Exception e) {
            throw new DphException(FeilmeldingForApplikasjonskvittering.SIGNATURFEIL, e);
        }
        SignerCertificateValidator digdirSigner = digdirSigner();
        try {
            digdirSigner.validate(getSigningCertificate(jws));
        } catch (CertificateException e) {
            throw new DphException(FeilmeldingForApplikasjonskvittering.SIGNATURFEIL, e);
        }
        return jws;
    }

    private static X509Certificate getSigningCertificate(JWSObject jws) throws CertificateException {
        try {
            List<X509Certificate> chain = X509CertChainUtils.parse(jws.getHeader().getX509CertChain());
            if (chain == null || chain.isEmpty()) {
                throw new CertificateException("No signing certificate in the JWS header");
            }
            return chain.getFirst();
        } catch (ParseException e) {
            throw new CertificateException("Could not parse the signing certificate in the JWS header", e);
        }
    }

    /**
     * Checks that the encrypted ASiC from the adapter is signed by DigDir, as the business document is, by decrypting
     * and reading all of it without keeping it. The ASiC is read again when the message is put on the queue.
     */
    public void verifyAsic(Resource encryptedAsic) {
        // Outside the try, so that a failure to look up the certificate is not taken for a bad signature
        SignerCertificateValidator digdirSigner = digdirSigner();
        try {
            // Decrypting is lazy: it happens while the ASiC is parsed
            Resource asic = decryptCMSDocument.decrypt(DecryptCMSDocument.Input.builder()
                .resource(encryptedAsic)
                .keystoreHelper(keystoreHelper)
                .build());
            asicParser.parse(asic, DphParcelService::readToTheEnd, digdirSigner);
        } catch (Exception e) {
            // Also when it cannot be decrypted or read, which includes a fault in our own keystore or disk: it is
            // handled the same way, as a fault between the integrasjonspunkt and the adapter, and not in the message
            throw new DphException(FeilmeldingForApplikasjonskvittering.SIGNATURFEIL, e);
        }
    }

    private static void readToTheEnd(String filename, InputStream inputStream) {
        try {
            inputStream.transferTo(OutputStream.nullOutputStream());
        } catch (IOException e) {
            throw new UncheckedIOException("Reading %s in the ASiC failed".formatted(filename), e);
        }
    }

    private SignerCertificateValidator digdirSigner() {
        return SignerCertificateValidator.acceptOnly(digdirBusinessCertificateSupplier.get());
    }

    public String decrypt(String jweToken) {
        try {
            return JsonWebEncryption.decrypt(jweToken, keystoreHelper.loadPrivateKey());
        } catch (Exception e) {
            throw new DphException(FeilmeldingForApplikasjonskvittering.UGYLIG_SERTIFIKAT, e);
        }
    }

    public InMemoryWithTempFileFallbackResource createAndEncryptAsic(Stream<? extends AsicEAttachable> attachments) {
        InMemoryWithTempFileFallbackResource resource = resourceFactory.getResource("dph-", ".asic.cms");
        createCmsEncryptedAsice.createCmsEncryptedAsice(
            CreateCMSEncryptedAsice.Input.builder()
                .documents(attachments)
                .certificate(digdirBusinessCertificateSupplier.get())
                .signatureMethod(SignatureMethod.CAdES)
                .signatureHelper(keystoreHelper.getSignatureHelper())
                .keyEncryptionScheme(CmsAlgorithm.RSAES_OAEP)
                .cmsEncryptionAlgorithm(CMSAlgorithm.AES256_GCM)
                .build(),
            resource
        );

        return resource;
    }

    /**
     * Copies the ASiC to a resource that is backed by a temporary file when it is large. The caller closes it, which
     * deletes the file. If copying fails, e.g. because the connection is lost, the resource is closed here.
     */
    public Resource getEncryptedAsic(Part part) {
        InMemoryWithTempFileFallbackResource resource = resourceFactory.getResource("dph-", ".asic.cms");
        try {
            ResourceUtils.copy(part.content(), resource);
        } catch (RuntimeException e) {
            try {
                resource.close();
            } catch (RuntimeException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
        return resource;
    }
}
