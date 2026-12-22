package no.difi.meldingsutveksling.dph.client.internal;

import no.difi.certvalidator.BusinessCertificateValidator;
import no.difi.meldingsutveksling.dph.client.DphException;
import no.difi.move.common.cert.KeystoreHelper;
import no.difi.move.common.config.KeystoreProperties;
import no.difi.move.common.dokumentpakking.AsicParser;
import no.difi.move.common.dokumentpakking.CreateAsice;
import no.difi.move.common.dokumentpakking.CreateCMSDocument;
import no.difi.move.common.dokumentpakking.CreateCMSEncryptedAsice;
import no.difi.move.common.dokumentpakking.DecryptCMSDocument;
import no.difi.move.common.dokumentpakking.VerifyJWT;
import no.difi.move.common.dokumentpakking.domain.Document;
import no.difi.move.common.io.InMemoryWithTempFileFallbackResourceFactory;
import no.difi.move.common.io.pipe.Plumber;
import no.difi.move.common.io.pipe.PromiseMaker;
import no.ks.fiks.hdir.FeilmeldingForApplikasjonskvittering;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Security;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.Mockito.mock;

/**
 * The integrasjonspunkt accepts a business document and ASiC from the adapter only when they are signed by DigDir. The
 * adapter is played by another {@link DphParcelService}, which signs with its own keystore and encrypts to the
 * integrasjonspunkt, as the adapter does.
 */
class DphParcelServiceSignerTest {

    private static final String PASSWORD = "changeit";

    private static KeystoreHelper integrasjonspunkt;
    private static KeystoreHelper digdir;
    private static KeystoreHelper other;

    @TempDir
    File temporaryFileDirectory;

    // The threads that write the pipes, stopped after each test so a stalled one does not live on
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private InMemoryWithTempFileFallbackResourceFactory resourceFactory;
    private CreateCMSEncryptedAsice createCmsEncryptedAsice;
    private DphParcelService target;

    @BeforeAll
    static void createKeystores() throws Exception {
        // As DokumentpakkingAutoConfig does
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
        integrasjonspunkt = keystore("CN=Integrasjonspunkt, O=Mottaker, C=NO");
        digdir = keystore("CN=DigDir, O=DIGITALISERINGSDIREKTORATET, C=NO");
        // The same name as DigDir, with another key
        other = keystore("CN=DigDir, O=DIGITALISERINGSDIREKTORATET, C=NO");
    }

    @BeforeEach
    void setUp() {
        resourceFactory = InMemoryWithTempFileFallbackResourceFactory.builder()
            .threshold(1000)
            .initialBufferSize(1000)
            .directory(temporaryFileDirectory)
            .build();
        @SuppressWarnings("unchecked")
        ObjectProvider<TransactionTemplate> noTransactions = mock(ObjectProvider.class);
        Plumber plumber = new Plumber(executor::execute);
        createCmsEncryptedAsice = new CreateCMSEncryptedAsice(new PromiseMaker(executor::execute, noTransactions),
            new CreateAsice(plumber), new CreateCMSDocument(plumber));
        // Any business certificate is valid here: what is tested is whose it is
        VerifyJWT verifyJWT = new VerifyJWT(mock(BusinessCertificateValidator.class));
        target = new DphParcelService(verifyJWT, null, integrasjonspunkt, null,
            digdir::getX509Certificate, resourceFactory, new DecryptCMSDocument(), new AsicParser());
    }

    @AfterEach
    void shutdown() {
        executor.shutdownNow();
    }

    @Test
    void decryptAndVerify_accepts_a_business_document_signed_by_digdir() {
        String jwe = adapter(digdir).signAndEncrypt("{\"payload\":1}");

        assertThat(target.decryptAndVerify(jwe).getPayload().toString()).isEqualTo("{\"payload\":1}");
    }

    @Test
    void decryptAndVerify_rejects_a_business_document_signed_by_another_valid_business_certificate() {
        String jwe = adapter(other).signAndEncrypt("{\"payload\":1}");

        assertThatExceptionOfType(DphException.class)
            .isThrownBy(() -> target.decryptAndVerify(jwe))
            .satisfies(e -> {
                assertThat(e.getErrorCode()).isEqualTo(FeilmeldingForApplikasjonskvittering.SIGNATURFEIL.getVerdi());
                assertThat(e.getStatusCode()).isNull();
                assertThat(e).hasCauseInstanceOf(CertificateException.class);
            });
    }

    @Test
    void verifyAsic_accepts_an_asic_signed_by_digdir() throws Exception {
        try (var encryptedAsic = adapter(digdir).createAndEncryptAsic(Stream.of(document()))) {
            assertThatNoException().isThrownBy(() -> target.verifyAsic(encryptedAsic));

            // Can still be read, as it is when the message is put on the queue
            try (InputStream inputStream = encryptedAsic.getInputStream()) {
                assertThat(inputStream.readAllBytes()).isNotEmpty();
            }
        }
    }

    @Test
    void verifyAsic_rejects_an_asic_signed_by_another_certificate() throws Exception {
        try (var encryptedAsic = adapter(other).createAndEncryptAsic(Stream.of(document()))) {
            assertThatExceptionOfType(DphException.class)
                .isThrownBy(() -> target.verifyAsic(encryptedAsic))
                .satisfies(e -> {
                    assertThat(e.getErrorCode()).isEqualTo(FeilmeldingForApplikasjonskvittering.SIGNATURFEIL.getVerdi());
                    assertThat(e.getStatusCode()).isNull();
                    assertThat(e).hasStackTraceContaining("Signer certificate is not accepted");
                });
        }
    }

    @Test
    void verifyAsic_rejects_what_is_not_an_encrypted_asic() {
        Resource notAnAsic = new ByteArrayResource("not an asic".getBytes(UTF_8));

        assertThatExceptionOfType(DphException.class)
            .isThrownBy(() -> target.verifyAsic(notAnAsic))
            .satisfies(e -> assertThat(e.getErrorCode()).isEqualTo(FeilmeldingForApplikasjonskvittering.SIGNATURFEIL.getVerdi()));
    }

    @Test
    void a_failure_to_look_up_the_certificate_of_digdir_is_not_taken_for_a_bad_signature() throws Exception {
        IllegalStateException lookupFailure = new IllegalStateException("Service Registry is unavailable");
        DphParcelService withoutDigdirCertificate = new DphParcelService(new VerifyJWT(mock(BusinessCertificateValidator.class)),
            null, integrasjonspunkt, null, () -> {
            throw lookupFailure;
        }, resourceFactory, new DecryptCMSDocument(), new AsicParser());
        String jwe = adapter(digdir).signAndEncrypt("{\"payload\":1}");

        assertThatExceptionOfType(IllegalStateException.class)
            .isThrownBy(() -> withoutDigdirCertificate.decryptAndVerify(jwe))
            .isSameAs(lookupFailure);
        try (var encryptedAsic = adapter(digdir).createAndEncryptAsic(Stream.of(document()))) {
            assertThatExceptionOfType(IllegalStateException.class)
                .isThrownBy(() -> withoutDigdirCertificate.verifyAsic(encryptedAsic))
                .isSameAs(lookupFailure);
        }
    }

    /**
     * The adapter, which signs with its own keystore and encrypts to the integrasjonspunkt
     */
    private DphParcelService adapter(KeystoreHelper adapterKeystore) {
        return new DphParcelService(null, null, adapterKeystore, createCmsEncryptedAsice,
            integrasjonspunkt::getX509Certificate, resourceFactory, null, null);
    }

    private static Document document() {
        return Document.builder()
            .filename("dialogmelding.xml")
            .mimeType("application/xml")
            .resource(new ByteArrayResource("<dialogmelding/>".getBytes(UTF_8)))
            .build();
    }

    private static KeystoreHelper keystore(String name) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        Instant now = Instant.now();
        X509Certificate certificate = new JcaX509CertificateConverter().getCertificate(new JcaX509v3CertificateBuilder(
            new X500Name(name),
            BigInteger.valueOf(now.toEpochMilli()),
            Date.from(now.minus(1, ChronoUnit.DAYS)),
            Date.from(now.plus(1, ChronoUnit.DAYS)),
            new X500Name(name),
            keyPair.getPublic())
            .build(new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate())));

        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(null, null);
        keyStore.setKeyEntry("key", keyPair.getPrivate(), PASSWORD.toCharArray(), new X509Certificate[]{certificate});
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        keyStore.store(out, PASSWORD.toCharArray());

        KeystoreProperties properties = new KeystoreProperties();
        properties.setAlias("key");
        properties.setPassword(PASSWORD);
        properties.setType("PKCS12");
        properties.setLockProvider(false);
        properties.setPath(new ByteArrayResource(out.toByteArray()));
        return new KeystoreHelper(properties);
    }
}
