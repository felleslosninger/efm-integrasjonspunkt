package no.difi.meldingsutveksling.ks.svarinn;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.move.common.dokumentpakking.domain.Document;
import no.difi.move.common.io.pipe.Plumber;
import no.difi.move.common.io.pipe.Reject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.restclient.RestTemplateBuilder;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tester at en nedlasting som ikke blir lest ferdig, gir tilkoblingen tilbake til HTTP-klientens pool.
 * <p>
 * Nedlastingen skriver til en pipe fra en egen tråd. Leser ingen videre fra pipen, venter den tråden til tråden som
 * leste sist er død, og det er en trådpooltråd som lever videre. Poolen har 5 tilkoblinger per rute, så etter 5 slike
 * nedlastinger ventet alle kall mot SvarInn i 3 minutter (connectionRequestTimeout) og feilet.
 * Her leser tråden som kjører testen under assertTimeoutPreemptively, og den lever så lenge testen pågår.
 */
class SvarInnServiceConnectionLeakIT {

    private static final String ORGNR = "910075918";
    // Større enn pipen (32 KiB), så nedlastingen blir stående og vente når ingen leser
    private static final byte[] LARGE_FILE = new byte[2 * 1024 * 1024];
    // Flere enn tilkoblingene per rute i poolen
    private static final int DOWNLOADS = 8;
    // Uten lekkasje tar dette noen få sekunder. Med lekkasje venter nedlasting nr. 6 i 3 minutter på en tilkobling
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    @RegisterExtension
    static WireMockExtension svarInn = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    private final Queue<Thread> downloadThreads = new ConcurrentLinkedQueue<>();
    private final Queue<Throwable> rejected = new ConcurrentLinkedQueue<>();
    private final Reject reject = rejected::add;

    private final IntegrasjonspunktProperties props = new IntegrasjonspunktProperties();
    private final SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor();
    private SvarInnClient client;
    private SvarInnFileDecryptor decryptor;
    private SvarInnService service;

    @BeforeEach
    void setUp() {
        props.getFiks().getInn()
                .setBaseUrl(svarInn.baseUrl() + "/tjenester/svarinn")
                .setUsername("svarinn-user")
                .setPassword("svarinn-password")
                .setOrgnr(ORGNR)
                .setConnectTimeout(5000)
                .setReadTimeout(5000);
        executor.setThreadFactory(runnable -> {
            Thread thread = new Thread(runnable);
            downloadThreads.add(thread);
            return thread;
        });
        client = new SvarInnClient(new Plumber(executor), props, new RestTemplateBuilder());
        decryptor = mock(SvarInnFileDecryptor.class);
        service = new SvarInnService(client, decryptor, props);

        svarInn.stubFor(get(urlPathEqualTo("/tjenester/svarinn/forsendelse/1"))
                .willReturn(aResponse().withStatus(200).withBody(LARGE_FILE)));
        svarInn.stubFor(get(urlPathEqualTo("/tjenester/svarinn/forsendelse/2"))
                .willReturn(aResponse().withStatus(500)));
        svarInn.stubFor(get(urlEqualTo("/tjenester/svarinn/mottaker/hentNyeForsendelser"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("[]")));
    }

    private static Forsendelse forsendelse(String id) {
        return new Forsendelse()
                .setId(id)
                .setDownloadUrl(svarInn.baseUrl() + "/tjenester/svarinn/forsendelse/" + id)
                .setMottaker(new Forsendelse.Mottaker().setOrgnr(ORGNR))
                .setFilmetadata(List.of());
    }

    /**
     * Som DecryptCMSDocument når forsendelsen er kryptert med en annen nøkkel: leser starten av filen og feiler.
     */
    private static Resource failingDecryption(Resource encrypted) {
        return new AbstractResource() {
            @Override
            public InputStream getInputStream() throws IOException {
                InputStream in = encrypted.getInputStream();
                in.readNBytes(1024);
                throw new IOException("Could not get CMS content stream");
            }

            @Override
            public String getDescription() {
                return "failing decryption";
            }
        };
    }

    /**
     * Leser de første bytene av filen og gir deretter opp, som når konverteringen feiler etter at nedlastingen har startet.
     */
    private static Resource partialRead(Resource encrypted) {
        return new AbstractResource() {
            @Override
            public InputStream getInputStream() throws IOException {
                InputStream in = encrypted.getInputStream();
                in.readNBytes(1024);
                return InputStream.nullInputStream();
            }

            @Override
            public String getDescription() {
                return "partial read";
            }
        };
    }

    /**
     * Venter til nedlastingene er ferdige, så alt de har sendt til reject er kommet fram.
     */
    private void awaitDownloads() throws InterruptedException {
        for (Thread thread : downloadThreads) {
            thread.join(TIMEOUT.toMillis());
            assertThat(thread.isAlive()).as("download thread %s is still running", thread.getName()).isFalse();
        }
    }

    @Test
    void connectionIsReleasedWhenDecryptionFails() {
        when(decryptor.decrypt(any())).thenAnswer(invocation -> failingDecryption(invocation.getArgument(0)));

        assertTimeoutPreemptively(TIMEOUT, () -> {
            for (int i = 0; i < DOWNLOADS; i++) {
                assertThatThrownBy(() -> service.getAttachments(forsendelse("1"), reject))
                        .isInstanceOf(IllegalStateException.class);
            }
            client.checkForNewMessages(ORGNR);
        });
    }

    @Test
    void connectionIsReleasedWhenAttachmentsAreClosedBeforeTheyAreRead() throws InterruptedException {
        when(decryptor.decrypt(any())).thenAnswer(invocation -> partialRead(invocation.getArgument(0)));

        assertTimeoutPreemptively(TIMEOUT, () -> {
            for (int i = 0; i < DOWNLOADS; i++) {
                try (Stream<Document> attachments = service.getAttachments(forsendelse("1"), reject)) {
                    assertThat(attachments).isNotNull();
                }
            }
            client.checkForNewMessages(ORGNR);
        });

        awaitDownloads();
        assertThat(downloadThreads).hasSize(DOWNLOADS);
        // Nedlastingene feiler fordi leseren lukket. Det skal ikke skjule feilen som fikk leseren til å stoppe
        assertThat(rejected).isEmpty();
    }

    @Test
    void failedDownloadIsRejectedAndFailsTheReaderAlsoWhenTheReaderClosesAfterwards() throws Exception {
        try (InputStream in = client.downloadZipFile(forsendelse("2"), reject)) {
            // Where the end would have been, so a cut-off file is not taken for a whole one
            assertThatThrownBy(in::readAllBytes)
                    .isInstanceOf(IOException.class)
                    .hasCauseInstanceOf(HttpServerErrorException.class);
        }

        awaitDownloads();
        assertThat(rejected).singleElement().isInstanceOf(HttpServerErrorException.class);
    }

    @Test
    void downloadThatFailsAfterTheDecryptedFileEndedMakesReadingTheAttachmentsFail() throws Exception {
        when(decryptor.decrypt(any())).thenAnswer(invocation ->
                decryptionThatEndsEarly(invocation.getArgument(0), 16));

        // WireMock retter Content-Length, så her svarer en egen server som lover flere byte enn den sender. Nedlastingen
        // feiler da på slutten, etter at dekrypteringen er ferdig
        // Samme adresse som i URL-en, også når Java foretrekker IPv6
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            // En virtuell tråd: den holder ikke JVM-en i live, og avbrytes den mens den venter på socketen, lukkes
            // socketen
            Thread serverThread = Thread.ofVirtual().start(() -> respondAndCutOff(server));
            try {
                runAgainstCutOffServer(server, serverThread);
            } finally {
                serverThread.interrupt();
            }
        }

        awaitDownloads();
        assertThat(rejected).singleElement().isInstanceOf(ResourceAccessException.class);
    }

    private void runAgainstCutOffServer(ServerSocket server, Thread serverThread) throws InterruptedException {
        String baseUrl = "http://127.0.0.1:" + server.getLocalPort() + "/tjenester/svarinn";
        props.getFiks().getInn().setBaseUrl(baseUrl);
        SvarInnService cutOffService = new SvarInnService(new SvarInnClient(new Plumber(executor), props,
                new RestTemplateBuilder()), decryptor, props);
        Forsendelse forsendelse = forsendelse("3").setDownloadUrl(baseUrl + "/forsendelse/3");

        assertTimeoutPreemptively(TIMEOUT, () -> {
            try (Stream<Document> attachments = cutOffService.getAttachments(forsendelse, reject)) {
                // Uten å lese nedlastingen til slutten ble vedleggene lest som hele, og feilen ble skjult da de
                // ble lukket
                assertThatThrownBy(() -> attachments.forEach(attachment -> {
                })).isInstanceOf(IOException.class).hasMessageContaining("downloading zip file");
            }
        });
        serverThread.join(TIMEOUT.toMillis());
        assertThat(serverThread.isAlive()).isFalse();
    }

    /**
     * Svarer på én forespørsel med LARGE_FILE, men lover 1024 byte mer, og lukker så tilkoblingen.
     */
    private static void respondAndCutOff(ServerSocket server) {
        try (Socket socket = server.accept()) {
            if (readRequest(socket.getInputStream()) == null) {
                return;
            }
            OutputStream out = socket.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + (LARGE_FILE.length + 1024) + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.write(LARGE_FILE);
            out.flush();
        } catch (IOException e) {
            // Klienten kan lukke før alt er sendt
        }
    }

    /**
     * Leser forespørselen til tom linje og returnerer den. Null hvis tilkoblingen ble lukket før det.
     */
    private static String readRequest(InputStream in) throws IOException {
        StringBuilder request = new StringBuilder();
        while (request.indexOf("\r\n\r\n") < 0) {
            int b = in.read();
            if (b < 0) {
                return null;
            }
            request.append((char) b);
        }
        return request.toString();
    }

    @Test
    void downloadIsAbortedInsteadOfReadToTheEndWhenTheReaderStops() throws Exception {
        // Lenger enn testen venter: leses resten av svaret ut, venter nedlastingen til read timeout
        props.getFiks().getInn().setReadTimeout((int) TIMEOUT.multipliedBy(2).toMillis());
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            // Virtuell, som over
            AtomicReference<String> request = new AtomicReference<>();
            Thread serverThread = Thread.ofVirtual().start(() -> respondAndPause(server, request));
            try {
                String baseUrl = "http://127.0.0.1:" + server.getLocalPort() + "/tjenester/svarinn";
                props.getFiks().getInn().setBaseUrl(baseUrl);
                SvarInnClient pausingClient = new SvarInnClient(new Plumber(executor), props, new RestTemplateBuilder());
                Forsendelse forsendelse = forsendelse("4").setDownloadUrl(baseUrl + "/forsendelse/4");

                try (InputStream in = pausingClient.downloadZipFile(forsendelse, reject)) {
                    // Som når mottaket feiler etter at nedlastingen har startet
                    in.readNBytes(1024);
                }

                // Nedlastingen er ferdig, og tilkoblingen er lukket, ikke gitt tilbake halvlest
                awaitDownloads();
                serverThread.join(TIMEOUT.toMillis());
                assertThat(serverThread.isAlive()).as("the connection is still open").isFalse();
                // Ellers kan svaret komme komprimert, og det kan ikke avbrytes
                assertThat(request.get()).containsIgnoringCase("Accept-Encoding: identity\r\n");
            } finally {
                serverThread.interrupt();
            }
        }

        // Nedlastingen feilet fordi leseren lukket, og det skal ikke skjule feilen som fikk leseren til å stoppe
        assertThat(rejected).isEmpty();
    }

    /**
     * Svarer på én forespørsel med starten av LARGE_FILE, og sender så ikke mer før klienten lukker tilkoblingen.
     */
    private static void respondAndPause(ServerSocket server, AtomicReference<String> request) {
        try (Socket socket = server.accept()) {
            InputStream in = socket.getInputStream();
            request.set(readRequest(in));
            if (request.get() == null) {
                return;
            }
            OutputStream out = socket.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + LARGE_FILE.length + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            // Mer enn pipen tar, så nedlastingen står og venter når leseren stopper
            out.write(LARGE_FILE, 0, 256 * 1024);
            out.flush();
            // Til klienten lukker
            while (in.read() >= 0) {
                // Klienten sender ikke mer
            }
        } catch (IOException e) {
            // Klienten kan lukke før alt er sendt
        }
    }

    @Test
    void attachmentsAreReadWhenNoMoreThanTheLimitIsLeftAfterTheEncryptedContent() throws Exception {
        when(decryptor.decrypt(any())).thenAnswer(invocation -> decryptionThatEndsEarly(invocation.getArgument(0),
                SvarInnService.MAX_BYTES_AFTER_ENCRYPTED_CONTENT));

        assertTimeoutPreemptively(TIMEOUT, () -> {
            try (Stream<Document> attachments = service.getAttachments(forsendelse("1"), reject)) {
                assertThat(attachments).extracting(Document::getFilename).containsExactly("arkivmelding.xml");
            }
        });

        awaitDownloads();
        assertThat(rejected).isEmpty();
    }

    @Test
    void tooMuchAfterTheEncryptedContentMakesReadingTheAttachmentsFail() throws Exception {
        when(decryptor.decrypt(any())).thenAnswer(invocation -> decryptionThatEndsEarly(invocation.getArgument(0),
                1024 * 1024));

        assertTimeoutPreemptively(TIMEOUT, () -> {
            try (Stream<Document> attachments = service.getAttachments(forsendelse("1"), reject)) {
                // Mer enn grensen etter det krypterte innholdet leses ikke, og mottaket feiler
                assertThatThrownBy(() -> attachments.forEach(attachment -> {
                })).isInstanceOf(IOException.class).hasMessageContaining("after the encrypted content");
            }
        });

        // Nedlastingen står og venter på en leser til den lukkes, og feiler da. Det skal ikke skjule feilen over
        awaitDownloads();
        assertThat(rejected).isEmpty();
    }

    @Test
    void tooMuchAfterTheLastFileInTheZipFileMakesReadingTheAttachmentsFail() throws Exception {
        // ZipInputStream leser noe forbi den siste filen før den gir opp, og det teller ikke grensen. Godt
        // over grensen, så det synes om resten leses
        int bytesAfterZip = SvarInnService.MAX_BYTES_AFTER_LAST_FILE + 1024 * 1024;
        AtomicReference<ByteArrayInputStream> decrypted = new AtomicReference<>();
        when(decryptor.decrypt(any())).thenAnswer(invocation -> decryption(invocation.getArgument(0), 0, bytesAfterZip,
                decrypted));

        assertTimeoutPreemptively(TIMEOUT, () -> {
            try (Stream<Document> attachments = service.getAttachments(forsendelse("1"), reject)) {
                // Mer enn grensen etter den siste filen leses ikke, og mottaket feiler
                assertThatThrownBy(() -> attachments.forEach(attachment -> {
                })).isInstanceOf(IOException.class).hasMessageContaining("after the last file");
            }
        });

        // Lesingen stopper én byte etter grensen, regnet fra der ZipInputStream stoppet
        byte[] zip = zipWith(bytesAfterZip);
        assertThat(zip.length - decrypted.get().available())
                .isEqualTo(readByZipInputStream(zip) + SvarInnService.MAX_BYTES_AFTER_LAST_FILE + 1);
        awaitDownloads();
        assertThat(rejected).isEmpty();
    }

    /**
     * Hvor mye ZipInputStream leser av zip før getNextEntry gir null.
     */
    private static long readByZipInputStream(byte[] zip) throws IOException {
        ByteArrayInputStream in = new ByteArrayInputStream(zip);
        ZipInputStream entries = new ZipInputStream(in);
        while (entries.getNextEntry() != null) {
            entries.readAllBytes();
        }
        return zip.length - in.available();
    }

    @Test
    void attachmentsAreReadWhenNoMoreThanTheLimitIsLeftAfterTheLastFileInTheZipFile() throws Exception {
        // Grensen gjelder alt etter den siste filen, også zip-filens egen fortegnelse og sluttpost
        when(decryptor.decrypt(any())).thenAnswer(invocation -> decryption(invocation.getArgument(0), 0,
                SvarInnService.MAX_BYTES_AFTER_LAST_FILE - 1024));

        assertTimeoutPreemptively(TIMEOUT, () -> {
            try (Stream<Document> attachments = service.getAttachments(forsendelse("1"), reject)) {
                assertThat(attachments).extracting(Document::getFilename).containsExactly("arkivmelding.xml");
            }
        });

        awaitDownloads();
        assertThat(rejected).isEmpty();
    }

    /**
     * Som DecryptCMSDocument når den krypterte filen har mer etter innholdet: leser LARGE_FILE unntatt de siste
     * bytesLeft bytene, og gir en hel zip-fil uten å lese resten.
     */
    private static Resource decryptionThatEndsEarly(Resource encrypted, int bytesLeft) {
        return decryption(encrypted, bytesLeft, 0);
    }

    /**
     * Leser LARGE_FILE unntatt de siste bytesLeft bytene, og gir en hel zip-fil med bytesAfterZip nullbyte etter.
     */
    private static Resource decryption(Resource encrypted, int bytesLeft, int bytesAfterZip) {
        return decryption(encrypted, bytesLeft, bytesAfterZip, new AtomicReference<>());
    }

    /**
     * Som over, og legger den dekrypterte filen i decrypted, så det kan sjekkes hvor mye av den som er lest.
     */
    private static Resource decryption(Resource encrypted, int bytesLeft, int bytesAfterZip,
                                       AtomicReference<ByteArrayInputStream> decrypted) {
        return new AbstractResource() {
            @Override
            public InputStream getInputStream() throws IOException {
                encrypted.getInputStream().readNBytes(LARGE_FILE.length - bytesLeft);
                decrypted.set(new ByteArrayInputStream(zipWith(bytesAfterZip)));
                return decrypted.get();
            }

            @Override
            public String getDescription() {
                return "decryption that ends early";
            }
        };
    }

    /**
     * En zip-fil med arkivmelding.xml, og bytesAfterZip nullbyte etter.
     */
    private static byte[] zipWith(int bytesAfterZip) throws IOException {
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(zip)) {
            out.putNextEntry(new ZipEntry("arkivmelding.xml"));
            out.write("<arkivmelding/>".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        zip.write(new byte[bytesAfterZip]);
        return zip.toByteArray();
    }
}
