package no.difi.meldingsutveksling.ks.svarinn;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.pipe.StrictPlumber;
import no.difi.move.common.dokumentpakking.domain.Document;
import no.difi.move.common.io.pipe.Reject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.boot.restclient.RestTemplateBuilder;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.web.client.HttpServerErrorException;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Stream;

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

    private SvarInnClient client;
    private SvarInnFileDecryptor decryptor;
    private SvarInnService service;

    @BeforeEach
    void setUp() {
        IntegrasjonspunktProperties props = new IntegrasjonspunktProperties();
        props.getFiks().getInn()
                .setBaseUrl(svarInn.baseUrl() + "/tjenester/svarinn")
                .setUsername("svarinn-user")
                .setPassword("svarinn-password")
                .setOrgnr(ORGNR)
                .setConnectTimeout(5000)
                .setReadTimeout(5000);
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor();
        executor.setThreadFactory(runnable -> {
            Thread thread = new Thread(runnable);
            downloadThreads.add(thread);
            return thread;
        });
        client = new SvarInnClient(new StrictPlumber(executor), props, new RestTemplateBuilder());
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
        // Rejected also when the reader closes after the failure
        assertThat(rejected).singleElement().isInstanceOf(HttpServerErrorException.class);
    }
}
