package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageService;
import no.difi.meldingsutveksling.services.Adresseregister;
import no.difi.move.common.cert.KeystoreHelper;
import no.difi.move.common.config.KeystoreProperties;
import no.difi.move.common.dokumentpakking.AsicParser;
import no.difi.move.common.dokumentpakking.CreateAsice;
import no.difi.move.common.dokumentpakking.CreateCMSDocument;
import no.difi.move.common.dokumentpakking.CreateCMSEncryptedAsice;
import no.difi.move.common.dokumentpakking.DecryptCMSDocument;
import no.difi.move.common.dokumentpakking.domain.Document;
import no.difi.move.common.io.pipe.Plumber;
import no.difi.move.common.io.pipe.PromiseMaker;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.security.Security;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// Reading a pipe can wait forever when something is wrong
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class AsicHandlerImplTest {

    private final KeystoreHelper keystoreHelper = new KeystoreHelper(keystoreProperties());
    private final List<Throwable> rejected = new CopyOnWriteArrayList<>();
    // The threads that write the pipes, interrupted after each test so a stalled one does not live on
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final NextMoveMessage message = mock(NextMoveMessage.class);
    private AsicHandlerImpl asicHandler;

    @BeforeAll
    static void addBouncyCastle() {
        // As DokumentpakkingAutoConfig does
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    @BeforeEach
    void setUp() {
        Plumber plumber = new Plumber(executor::execute);
        // The PromiseMaker is only used when the asic is written to a given resource, not when it is returned
        CreateCMSEncryptedAsice createCMSEncryptedAsice = new CreateCMSEncryptedAsice(mock(PromiseMaker.class),
            new CreateAsice(plumber), new CreateCMSDocument(plumber));
        // No manifest: CreateAsice leaves it out
        ManifestFactory manifestFactory = mock(ManifestFactory.class);
        asicHandler = new AsicHandlerImpl(keystoreHelper, mock(Adresseregister.class), createCMSEncryptedAsice,
            manifestFactory, mock(NextMoveMessageService.class));
        when(message.getServiceIdentifier()).thenReturn(ServiceIdentifier.DPF);
    }

    @AfterEach
    void shutdown() {
        executor.shutdownNow();
    }

    @Test
    void createsTheEncryptedAsicWithAllDocuments() throws IOException {
        Resource encryptedAsic = asicHandler.createCmsEncryptedAsice(message, document("arkivmelding.xml", "<arkivmelding/>"),
            Stream.of(document("primary.html", "<h1>Primary</h1>")), keystoreHelper.getX509Certificate(), rejected::add);

        List<Document> documents = new AsicParser().parse(decrypt(encryptedAsic));

        assertThat(documents).extracting(Document::getFilename).containsExactly("arkivmelding.xml", "primary.html");
        assertThat(documents.get(1).getResource().getContentAsString(UTF_8)).isEqualTo("<h1>Primary</h1>");
        assertThat(rejected).isEmpty();
    }

    @Test
    void readingTheEncryptedAsicFailsWhenAnAttachmentFailsHalfway() throws IOException {
        IOException failure = new IOException("Connection reset");
        Document brokenOff = Document.builder()
            .filename("primary.html")
            .mimeType("text/html")
            .resource(new InputStreamResource(breaksOffAfter("<h1>Prim".getBytes(UTF_8), failure)))
            .build();

        Resource encryptedAsic = asicHandler.createCmsEncryptedAsice(message, document("arkivmelding.xml", "<arkivmelding/>"),
            Stream.of(brokenOff), keystoreHelper.getX509Certificate(), rejected::add);

        try (InputStream inputStream = encryptedAsic.getInputStream()) {
            // Before, the encrypted asic ended where the attachment failed, and was stored as if it were whole
            assertThatThrownBy(inputStream::readAllBytes).isInstanceOf(IOException.class).hasRootCause(failure);
        }
        // The failure of the attachment is the one that is reported, not the failures it caused further on
        assertThat(rejected.getFirst()).hasRootCause(failure);
    }

    private ByteArrayResource decrypt(Resource encryptedAsic) throws IOException {
        // To the end, so the asic has been written, and a failure reported, before rejected is checked. The decryption
        // can stop before the end.
        ByteArrayResource whole;
        try (InputStream inputStream = encryptedAsic.getInputStream()) {
            whole = new ByteArrayResource(inputStream.readAllBytes());
        }
        Resource decrypted = new DecryptCMSDocument().decrypt(DecryptCMSDocument.Input.builder()
            .resource(whole)
            .keystoreHelper(keystoreHelper)
            .build());
        try (InputStream inputStream = decrypted.getInputStream()) {
            return new ByteArrayResource(inputStream.readAllBytes());
        }
    }

    private static Document document(String filename, String content) {
        return Document.builder()
            .filename(filename)
            .mimeType(filename.endsWith(".xml") ? "application/xml" : "text/html")
            .resource(new ByteArrayResource(content.getBytes(UTF_8)))
            .build();
    }

    private static InputStream breaksOffAfter(byte[] bytes, IOException failure) {
        return new SequenceInputStream(new ByteArrayInputStream(bytes), new InputStream() {
            @Override
            public int read() throws IOException {
                throw failure;
            }
        });
    }

    private static KeystoreProperties keystoreProperties() {
        KeystoreProperties properties = new KeystoreProperties();
        properties.setLockProvider(false);
        properties.setAlias("910077473");
        properties.setPassword("changeit");
        // The keystore of the Cucumber tests
        properties.setPath(new ClassPathResource("/no/difi/meldingsutveksling/cucumber/cucumber.p12"));
        return properties;
    }
}
