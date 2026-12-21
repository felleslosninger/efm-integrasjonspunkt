package no.difi.meldingsutveksling.ks.svarut.ws;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.OptionalCryptoMessagePersister;
import no.difi.meldingsutveksling.arkivmelding.ArkivmeldingUtil;
import no.difi.meldingsutveksling.config.FiksConfig;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.nextmove.ArkivmeldingMessage;
import no.difi.meldingsutveksling.nextmove.BusinessMessageFile;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.meldingsutveksling.serviceregistry.ServiceRegistryLookup;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.BrregPostadresse;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.EntityType;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.InfoRecord;
import no.difi.meldingsutveksling.status.MessageStatusFactory;
import no.difi.move.common.dokumentpakking.CreateCMSDocument;
import no.difi.move.common.io.pipe.PipeResource;
import no.difi.move.common.io.pipe.Plumber;
import no.difi.move.common.io.pipe.Reject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Tester sendingen til SvarUt over SOAP (difi.move.fiks.ut.type=ws) med den ekte SOAP-klienten mot en WireMock-server.
 * Krypteringen er erstattet med en pipe som skriver innholdet ukryptert i en annen tråd, slik at dokumentene, som i
 * produksjon, bare kan leses én gang, og slik at en kryptering som ikke blir lest, blir stående og vente på en leser.
 */
class SvarUtWebServiceClientIT {

    private static final String PATH = "/tjenester/forsendelseservice/ForsendelsesServiceV9";
    private static final String MESSAGE_ID = "0b6bb8f1-5f3f-4d6b-9b0e-2b8a5d3c1e7a";
    private static final String SENDER = "910075918";
    private static final String RECEIVER = "910076787";
    // Mer enn pipen rommer, slik at en kryptering som ikke blir lest, ikke blir ferdig
    private static final String HOVEDDOKUMENT = "PDF-innhold" + "x".repeat(100_000);
    private static final String VEDLEGG = "TXT-innhold" + "y".repeat(100_000);

    @RegisterExtension
    static WireMockExtension svarUt = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    private final OptionalCryptoMessagePersister persister = mock(OptionalCryptoMessagePersister.class);
    private final CreateCMSDocument createCMSDocument = mock(CreateCMSDocument.class);
    private final ServiceRegistryLookup serviceRegistry = mock(ServiceRegistryLookup.class);
    private final Reject reject = mock(Reject.class);
    private ThreadPoolTaskExecutor executor;
    private Plumber plumber;

    @BeforeEach
    void setUp() throws Exception {
        // Som TaskExecutorConfig: en ny tråd for hver oppgave når de som finnes er opptatt
        executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setQueueCapacity(0);
        executor.initialize();
        plumber = new Plumber(executor);

        given(persister.read(MESSAGE_ID, "arkivmelding.xml")).willReturn(new ClassPathResource("svarut-rest/arkivmelding.xml"));
        given(persister.read(MESSAGE_ID, "hoveddokument.pdf")).willReturn(resource(HOVEDDOKUMENT));
        given(persister.read(MESSAGE_ID, "vedlegg.txt")).willReturn(resource(VEDLEGG));
        given(createCMSDocument.encrypt(any(CreateCMSDocument.Input.class), any(Reject.class)))
            .willAnswer(i -> encrypted(i.getArgument(0, CreateCMSDocument.Input.class).getResource(), i.getArgument(1, Reject.class)));
        given(serviceRegistry.getInfoRecord(any())).willReturn(new InfoRecord(RECEIVER, "Mottaker kommune",
            new EntityType("Organisasjonsledd", "ORGL"), new BrregPostadresse("Mottakervegen 1", "5000", "Bergen", "Norge")));
    }

    @AfterEach
    void tearDown() {
        executor.shutdown();
    }

    @Test
    void sendMessage_sendsDocumentsAsAttachments() throws Exception {
        stubSendOk();

        String result = client(svarUt.baseUrl()).sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), reject);

        assertThat(result).isEqualTo("svarut-id");
        String body = requestBody();
        assertThat(attachments(body)).containsExactly(HOVEDDOKUMENT, VEDLEGG);
        assertThat(count(body, "<filnavn>hoveddokument.pdf</filnavn>")).isOne();
        assertThat(count(body, "<filnavn>vedlegg.txt</filnavn>")).isOne();
        // Hvert dokument krypteres én gang, og ikke arkivmelding.xml
        then(createCMSDocument).should(times(2)).encrypt(any(CreateCMSDocument.Input.class), any(Reject.class));
        assertNoEncryptionLeftWaiting();
        verifyNoInteractions(reject);
    }

    /**
     * Klienten kobler seg til SvarUt før vedleggene leses. Var krypteringen startet allerede, ble den stående og vente
     * på en leser, og hvert nytt forsøk mens SvarUt ikke kunne nås, kostet en tråd per dokument.
     */
    @Test
    void sendMessage_svarUtCannotBeReached_leavesNoEncryptionWaiting() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        SvarUtWebServiceClient client = client("http://localhost:" + port);

        assertThatThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), reject))
            .hasRootCauseInstanceOf(java.net.ConnectException.class);
        assertNoEncryptionLeftWaiting();
        verifyNoInteractions(reject);
    }

    /**
     * Hoveddokumentet ble kryptert før mappingen av vedlegget feilet, og ble aldri lest.
     */
    @Test
    void sendMessage_referencedFileMissing_leavesNoEncryptionWaiting() throws Exception {
        givenArkivmelding(arkivmelding().replace("<referanseDokumentfil>vedlegg.txt<", "<referanseDokumentfil>mangler.txt<"));
        stubSendOk();

        assertThatThrownBy(() -> client(svarUt.baseUrl()).sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), reject))
            .hasMessage("File 'mangler.txt' referenced in '%s' not found".formatted(MESSAGE_ID));
        assertNoEncryptionLeftWaiting();
        assertThat(svarUt.getAllServeEvents()).isEmpty();
        verifyNoInteractions(reject);
    }

    @Test
    void sendMessage_fileReferencedFromSeveralDokumentobjekt_sendsItOnce() throws Exception {
        String arkivmelding = arkivmelding();
        String hoveddokumentObjekt = arkivmelding.replaceFirst("(?s).*(<dokumentobjekt>(?:(?!</dokumentobjekt>).)*hoveddokument\\.pdf.*?</dokumentobjekt>).*", "$1");
        // Vedlegget står først i arkivmeldingen, og viser også til hoveddokumentet
        givenArkivmelding(arkivmelding.replaceFirst("</dokumentobjekt>", "</dokumentobjekt>" + hoveddokumentObjekt));
        stubSendOk();

        client(svarUt.baseUrl()).sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), reject);

        String body = requestBody();
        assertThat(attachments(body)).containsExactly(HOVEDDOKUMENT, VEDLEGG);
        assertThat(count(body, "<filnavn>hoveddokument.pdf</filnavn>")).isOne();
        then(createCMSDocument).should(times(2)).encrypt(any(CreateCMSDocument.Input.class), any(Reject.class));
        assertNoEncryptionLeftWaiting();
        verifyNoInteractions(reject);
    }

    /**
     * Vedleggene er lest før SvarUt svarer, så en SOAP-fault rapporteres som den er, og ikke som en feil i en pipe.
     */
    @Test
    void sendMessage_soapFault_failsWithTheFault() throws Exception {
        svarUt.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(500)
            .withHeader("Content-Type", "application/soap+xml; charset=utf-8")
            .withBody("""
                <env:Envelope xmlns:env="http://www.w3.org/2003/05/soap-envelope">
                  <env:Body>
                    <env:Fault>
                      <env:Code><env:Value>env:Receiver</env:Value></env:Code>
                      <env:Reason><env:Text xml:lang="no">Duplikat forsendelse</env:Text></env:Reason>
                    </env:Fault>
                  </env:Body>
                </env:Envelope>""")));

        assertThatThrownBy(() -> client(svarUt.baseUrl()).sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), reject))
            .isInstanceOf(QueueInterruptException.class)
            .hasMessageContaining("Duplikat forsendelse");
        assertNoEncryptionLeftWaiting();
        verifyNoInteractions(reject);
    }

    /**
     * Et dokument som er delvis lest når krypteringen feiler, skal ikke bli sendt avkortet, og feilen skal være den
     * sendingen feiler med.
     */
    @Test
    void sendMessage_encryptionFailsAfterPartOfDocument_failsWithThatErrorWithoutSending() throws Exception {
        given(persister.read(MESSAGE_ID, "vedlegg.txt")).willReturn(new ByteArrayResource(new byte[0]) {
            @Override
            public InputStream getInputStream() {
                return new SequenceInputStream(new ByteArrayInputStream(new byte[100_000]), new InputStream() {
                    @Override
                    public int read() throws IOException {
                        throw new IOException("Kryptering feilet underveis");
                    }
                });
            }
        });
        stubSendOk();

        assertThatThrownBy(() -> client(svarUt.baseUrl()).sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), reject))
            .hasRootCauseInstanceOf(IOException.class)
            .hasRootCauseMessage("Kryptering feilet underveis");
        assertThat(svarUt.getAllServeEvents()).isEmpty();
        assertNoEncryptionLeftWaiting();
        verifyNoInteractions(reject);
    }

    private SvarUtWebServiceClient client(String baseUrl) throws Exception {
        IntegrasjonspunktProperties properties = new IntegrasjonspunktProperties();
        FiksConfig fiks = new FiksConfig();
        fiks.getUt().setKonteringsKode("kontering");
        fiks.getUt().setUsername("bruker");
        fiks.getUt().setPassword("passord");
        fiks.getUt().getWs().setEndpointUrl(URI.create(baseUrl + PATH).toURL());
        properties.setFiks(fiks);
        properties.setOrg(new IntegrasjonspunktProperties.Organization().setNumber(SENDER));

        SvarUtWebServiceConfiguration config = new SvarUtWebServiceConfiguration(properties);
        return config.svarUtWebServiceClient(
            config.fiksWebServiceMapper(serviceRegistry, persister, createCMSDocument, new ArkivmeldingUtil(), () -> null),
            config.fiksWebServiceStatusMapper(new MessageStatusFactory(Clock.systemUTC())),
            config.svarUtInternalWebServiceClientHolder(List.of(config.svarUtFaultInterceptor())));
    }

    private static void stubSendOk() {
        svarUt.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/soap+xml; charset=utf-8")
            .withBody("""
                <env:Envelope xmlns:env="http://www.w3.org/2003/05/soap-envelope">
                  <env:Body>
                    <ns:sendForsendelseMedIdResponse xmlns:ns="http://www.ks.no/svarut/servicesV9">
                      <return>svarut-id</return>
                    </ns:sendForsendelseMedIdResponse>
                  </env:Body>
                </env:Envelope>""")));
    }

    private static String requestBody() {
        svarUt.verify(1, postRequestedFor(urlEqualTo(PATH)));
        return svarUt.getAllServeEvents().getFirst().getRequest().getBodyAsString();
    }

    /**
     * Innholdet i vedleggene (MTOM), i rekkefølgen de står i forespørselen.
     */
    private static List<String> attachments(String body) {
        String delimiter = body.strip().lines().findFirst().orElseThrow();
        return Arrays.stream(body.split(Pattern.quote("\r\n" + delimiter)))
            .map(part -> part.split("\r\n\r\n", 2))
            .filter(part -> part.length == 2 && part[0].contains("Content-ID") && !part[0].contains("application/xop+xml"))
            .map(part -> part[1])
            .toList();
    }

    private static int count(String s, String sub) {
        int count = 0;
        for (int i = s.indexOf(sub); i >= 0; i = s.indexOf(sub, i + sub.length())) {
            count++;
        }
        return count;
    }

    /**
     * En kryptering som blir stående og vente på en leser, holder en tråd til integrasjonspunktet stoppes.
     */
    private void assertNoEncryptionLeftWaiting() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (executor.getActiveCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(executor.getActiveCount()).as("encryptions still running").isZero();
    }

    private static String arkivmelding() throws IOException {
        return new ClassPathResource("svarut-rest/arkivmelding.xml").getContentAsString(StandardCharsets.UTF_8);
    }

    private void givenArkivmelding(String arkivmelding) throws IOException {
        given(persister.read(MESSAGE_ID, "arkivmelding.xml")).willReturn(resource(arkivmelding));
    }

    private static Resource resource(String content) {
        return new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Som CreateCMSDocument.encrypt, uten å kryptere: innholdet skrives til en pipe i en annen tråd, og kan bare leses
     * én gang.
     */
    private Resource encrypted(Resource resource, Reject reject) {
        return new PipeResource(plumber.pipe("Encrypting", inlet -> {
            try (InputStream inputStream = resource.getInputStream()) {
                inputStream.transferTo(inlet);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, reject), "Encrypted " + resource.getDescription());
    }

    private static NextMoveOutMessage message() {
        StandardBusinessDocument sbd = new StandardBusinessDocument();
        sbd.setAny(new ArkivmeldingMessage());
        NextMoveOutMessage message = new NextMoveOutMessage(MESSAGE_ID, MESSAGE_ID, "process", RECEIVER, SENDER, ServiceIdentifier.DPF, sbd);
        message.setFiles(Set.of(
            file("arkivmelding.xml", "application/xml"),
            file("hoveddokument.pdf", "application/pdf"),
            file("vedlegg.txt", "text/plain")));
        return message;
    }

    private static BusinessMessageFile file(String filename, String mimetype) {
        return new BusinessMessageFile().setIdentifier(filename).setFilename(filename).setMimetype(mimetype);
    }
}
