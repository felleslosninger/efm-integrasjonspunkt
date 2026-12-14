package no.difi.meldingsutveksling.dpi.client;

import tools.jackson.databind.json.JsonMapper;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.matching.RequestPatternBuilder;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.nimbusds.jose.Payload;
import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;
import jakarta.mail.util.SharedByteArrayInputStream;
import lombok.SneakyThrows;
import net.javacrumbs.jsonunit.core.Option;
import no.difi.meldingsutveksling.UUIDGenerator;
import no.difi.meldingsutveksling.domain.Iso6523;
import no.difi.meldingsutveksling.domain.sbdh.Authority;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.dpi.client.domain.*;
import no.difi.meldingsutveksling.dpi.client.domain.messagetypes.*;
import no.difi.meldingsutveksling.dpi.client.domain.sbd.*;
import no.difi.meldingsutveksling.dpi.client.internal.DpiMapper;
import no.difi.meldingsutveksling.dpi.client.internal.UnpackJWT;
import no.difi.meldingsutveksling.dpi.client.internal.UnpackStandardBusinessDocument;
import no.difi.move.common.cert.KeystoreHelper;
import no.difi.move.common.dokumentpakking.DecryptCMSDocument;
import no.difi.move.common.dokumentpakking.config.DokumentpakkingAutoConfig;
import no.difi.move.common.dokumentpakking.domain.Parcel;
import no.difi.move.common.io.InMemoryWithTempFileFallbackResource;
import no.difi.move.common.io.ResourceUtils;
import no.difi.move.common.io.pipe.Plumber;
import no.difi.move.common.io.pipe.PromiseMaker;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.netty.http.client.PrematureCloseException;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static net.javacrumbs.jsonunit.core.ConfigurationWhen.paths;
import static net.javacrumbs.jsonunit.core.ConfigurationWhen.then;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = {
    DpiClientTestConfig.class,
    DpiClientConfig.class,
    DokumentpakkingAutoConfig.class,
    TaskExecutorConfig.class,
    PromiseMaker.class,
    Plumber.class
})
@ActiveProfiles("test")
class DpiClientIT {

    // Fixed port, matching the DPI and Maskinporten URLs in src/test/resources/application.yml
    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
        .options(wireMockConfig().port(8900))
        .build();

    @MockitoBean
    private TransactionTemplate transactionTemplate;

    @Mock
    private TransactionStatus transactionStatus;

    @Autowired
    private DpiClient dpiClient;

    @Autowired
    private ShipmentFactory shipmentFactory;

    @Autowired
    private DecryptCMSDocument decryptCMSDocument;

    @Autowired
    private KeystoreHelper serverKeystoreHelper;

    @Autowired
    private ParcelParser parcelParser;

    @Autowired
    private UnpackJWT unpackJWT;

    @Autowired
    private CreateReceiptJWT createReceiptJWT;

    @Autowired
    private DpiMapper dpiMapper;

    @Autowired
    private CreateLeveringskvittering createLeveringskvittering;

    @Autowired
    private UnpackStandardBusinessDocument unpackStandardBusinessDocument;

    @MockitoBean
    private UUIDGenerator uuidGenerator;

    @Value("classpath:/digital_ready_for_send-sbd.json")
    private Resource digitalReadyForSendSbd;

    @Value("classpath:/utskrift_ready_for_send-sbd.json")
    private Resource utskriftReadyForSendSbd;

    @Value("classpath:/svada.pdf")
    private Resource hoveddokument;

    @Value("classpath:/bilde.png")
    private Resource vedlegg;

    @Value("classpath:/c2.cer")
    private Resource sertifikat;

    @Value("classpath:/message_statuses.json")
    private Resource messageStatusesResource;

    @BeforeEach
    public void beforeEach() {
        when(transactionTemplate.execute(any()))
            .thenAnswer(invocation -> invocation.<TransactionCallback<Boolean>>getArgument(0).doInTransaction(transactionStatus));

        wireMock.stubFor(post(urlPathEqualTo("/token"))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .withBody("{ \"access_token\" : \"DummyMaskinportenToken\" }")
            ));
    }

    @Test
    void testSendDigital() {
        testSend(getDpiDigitalTestInput(), digitalReadyForSendSbd);
    }

    private DpiTestInput getDpiDigitalTestInput() {
        return createDpiTestInput(new Digital()
            .setAvsender(new Avsender()
                .setVirksomhetsidentifikator(
                    new Identifikator()
                        .setAuthority(Authority.ISO6523_ACTORID_UPIS)
                        .setValue("0192:999888999")
                ))
            .setMottaker(new Personmottaker()
                .setPostkasseadresse("ola.nordmann#9YDT")
            )
            .setSikkerhetsnivaa(3)
            .setVirkningsdato(LocalDate.parse("2021-01-01"))
            .setVirkningstidspunkt(OffsetDateTime.parse("2021-01-01T08:00:00.000+01:00"))
            .setAapningskvittering(false)
            .setIkkesensitivtittel("ikkeSensitivTittel")
            .setSpraak("NO")
            .setVarsler(new Varsler()
                .setEpostvarsel(new Epostvarsel()
                    .setEpostadresse("test@epost.no")
                    .setVarslingstekst("Dette er en varslingstekst")
                    .setRepetisjoner(Arrays.asList(1, 7)))
                .setSmsvarsel(new Smsvarsel()
                    .setMobiltelefonnummer("12345678")
                    .setVarslingstekst("Dette er en varslingstekst")
                    .setRepetisjoner(Arrays.asList(1, 7)))
            )
        );
    }

    @Test
    void testSendFysisk() {
        testSend(createDpiTestInput(new Utskrift()
            .setAvsender(new Avsender()
                .setVirksomhetsidentifikator(new Identifikator()
                    .setAuthority(Authority.ISO6523_ACTORID_UPIS)
                    .setValue("0192:999888999")))
            .setMottaker(new AdresseInformasjon()
                .setNavn("navn")
                .setAdresselinje1("adresselinje1")
                .setAdresselinje2("adresselinje2")
                .setAdresselinje3("adresselinje3")
                .setAdresselinje4("adresselinje4")
                .setLand("land"))
            .setUtskriftstype(Utskrift.Utskriftstype.SORT_HVIT)
            .setPosttype(Utskrift.Posttype.B)
            .setRetur(new Retur()
                .setMottaker(new AdresseInformasjon()
                    .setNavn("navn")
                    .setAdresselinje1("adresselinje1")
                    .setAdresselinje2("adresselinje2")
                    .setAdresselinje3("adresselinje3")
                    .setPostnummer("1234")
                    .setPoststed("poststed"))
                .setReturposthaandtering(Retur.Returposthaandtering.DIREKTE_RETUR))
        ), utskriftReadyForSendSbd);
    }

    private DpiTestInput createDpiTestInput(BusinessMessage businessMessage) {
        return new DpiTestInput()
            .setSender(Iso6523.parse("0192:987654321"))
            .setReceiver(Iso6523.parse("0192:123456789"))
            .setMessageId("ff88849c-e281-4809-8555-7cd54952b916")
            .setConversationId("37efbd4c-413d-4e2c-bbc5-257ef4a65a45")
            .setExpectedResponseDateTime(OffsetDateTime.parse("2021-04-21T15:29:58.753+02:00"))
            .setBusinessMessage(businessMessage)
            .setMainDocument(hoveddokument)
            .setAttachments(Collections.singletonList(vedlegg))
            .setMailbox("dummy")
            .setReceiverCertificate(sertifikat);
    }

    @Test
    void testSendWhenResponseError() {
        ResponseDefinitionBuilder httpResponse = aResponse()
            .withBody("{}")
            .withStatus(400);

        DpiTestInput input = getDpiDigitalTestInput();

        assertThatThrownBy(() -> send(input, httpResponse))
            .isInstanceOf(DpiException.class)
            .hasMessage("400 Bad Request from POST http://localhost:8900/dpi/messages/out:%n{}".formatted());
    }

    @Test
    void testGetMessageStatuses() {
        UUID uuid = UUID.randomUUID();

        wireMock.stubFor(get(urlPathEqualTo("/dpi/messages/out/%s/statuses".formatted(uuid)))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .withBody(ResourceUtils.toByteArray(messageStatusesResource))
            ));

        StepVerifier.create(dpiClient.getMessageStatuses(uuid))
            .recordWith(ArrayList::new)
            .thenConsumeWhile(x -> true)
            .consumeRecordedWith(elements -> assertThat(elements)
                .containsExactly(
                    new MessageStatus()
                        .setStatus(ReceiptStatus.OPPRETTET)
                        .setTimestamp(OffsetDateTime.parse("2021-06-29T05:49:47Z")),
                    new MessageStatus()
                        .setStatus(ReceiptStatus.SENDT)
                        .setTimestamp(OffsetDateTime.parse("2021-06-29T07:12:40Z"))
                ))
            .verifyComplete();

        wireMock.verify(getRequestedFor(urlPathEqualTo("/dpi/messages/out/%s/statuses".formatted(uuid))));
    }

    @Test
    void testGetMessageStatusesReturnsNoStatusesWhenNotFound() {
        UUID uuid = UUID.randomUUID();

        wireMock.stubFor(get(urlPathEqualTo("/dpi/messages/out/%s/statuses".formatted(uuid)))
            .willReturn(aResponse()
                .withStatus(404)
                .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                .withBody("""
                    {"title":"NOT_FOUND","status":404,"detail":"404006: No document status found for %s"}""".formatted(uuid))
            ));

        StepVerifier.create(dpiClient.getMessageStatuses(uuid))
            .verifyComplete();

        wireMock.verify(getRequestedFor(urlPathEqualTo("/dpi/messages/out/%s/statuses".formatted(uuid))));
    }

    @Test
    void testGetMessageStatusesFailsOnOtherNotFound() {
        UUID uuid = UUID.randomUUID();

        // E.g. a wrong base URL
        wireMock.stubFor(get(urlPathEqualTo("/dpi/messages/out/%s/statuses".formatted(uuid)))
            .willReturn(aResponse()
                .withStatus(404)
                .withBody("Not Found")
            ));

        StepVerifier.create(dpiClient.getMessageStatuses(uuid))
            .expectErrorSatisfies(e -> assertThat(e)
                .isInstanceOf(DpiException.class)
                .hasMessage("404 Not Found from GET http://localhost:8900/dpi/messages/out/%s/statuses:%nNot Found".formatted(uuid)))
            .verify();
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 500})
    void testGetMessageStatusesFailsOnOtherErrors(int status) {
        UUID uuid = UUID.randomUUID();

        wireMock.stubFor(get(urlPathEqualTo("/dpi/messages/out/%s/statuses".formatted(uuid)))
            .willReturn(aResponse()
                .withStatus(status)
                .withBody("{}")
            ));

        StepVerifier.create(dpiClient.getMessageStatuses(uuid))
            .expectError(DpiException.class)
            .verify();
    }

    @Test
    void testGetMessageStatusesRetriesOnceWhenConnectionClosedBeforeResponse() {
        UUID uuid = UUID.randomUUID();
        String path = "/dpi/messages/out/%s/statuses".formatted(uuid);

        // E.g. corner 2 closed a pooled keep-alive connection just as it was reused
        wireMock.stubFor(get(urlPathEqualTo(path))
            .inScenario("premature close")
            .whenScenarioStateIs(Scenario.STARTED)
            .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE))
            .willSetStateTo("connection closed"));
        wireMock.stubFor(get(urlPathEqualTo(path))
            .inScenario("premature close")
            .whenScenarioStateIs("connection closed")
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .withBody(ResourceUtils.toByteArray(messageStatusesResource))
            ));

        StepVerifier.create(dpiClient.getMessageStatuses(uuid))
            .expectNextCount(2)
            .verifyComplete();

        wireMock.verify(2, getRequestedFor(urlPathEqualTo(path)));
    }

    @Test
    void testGetMessageStatusesFailsWhenConnectionClosedBeforeResponseTwice() {
        UUID uuid = UUID.randomUUID();
        String path = "/dpi/messages/out/%s/statuses".formatted(uuid);

        wireMock.stubFor(get(urlPathEqualTo(path))
            .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE)));

        StepVerifier.create(dpiClient.getMessageStatuses(uuid))
            .expectErrorSatisfies(e -> assertThat(e)
                .isInstanceOf(WebClientRequestException.class)
                .hasCauseInstanceOf(PrematureCloseException.class))
            .verify();

        wireMock.verify(2, getRequestedFor(urlPathEqualTo(path)));
    }

    @Test
    void testGetMessagesRetriesOnceWhenConnectionClosedBeforeResponse() {
        wireMock.stubFor(get(urlPathEqualTo("/dpi/messages/in"))
            .inScenario("premature close")
            .whenScenarioStateIs(Scenario.STARTED)
            .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE))
            .willSetStateTo("connection closed"));
        wireMock.stubFor(get(urlPathEqualTo("/dpi/messages/in"))
            .inScenario("premature close")
            .whenScenarioStateIs("connection closed")
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .withBody("[]")
            ));

        StepVerifier.create(dpiClient.getMessages(new GetMessagesInput()))
            .verifyComplete();

        wireMock.verify(2, getRequestedFor(urlPathEqualTo("/dpi/messages/in")));
    }

    @Test
    void testGetMessagesRetriesOnceWhenConnectionResetBeforeResponse() {
        // E.g. corner 2, or a firewall or load balancer in front of it, reset a pooled keep-alive connection
        wireMock.stubFor(get(urlPathEqualTo("/dpi/messages/in"))
            .inScenario("connection reset")
            .whenScenarioStateIs(Scenario.STARTED)
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER))
            .willSetStateTo("connection reset"));
        wireMock.stubFor(get(urlPathEqualTo("/dpi/messages/in"))
            .inScenario("connection reset")
            .whenScenarioStateIs("connection reset")
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .withBody("[]")
            ));

        StepVerifier.create(dpiClient.getMessages(new GetMessagesInput()))
            .verifyComplete();

        wireMock.verify(2, getRequestedFor(urlPathEqualTo("/dpi/messages/in")));
    }

    @Test
    void testGetMessagesFailsWhenConnectionResetBeforeResponseTwice() {
        wireMock.stubFor(get(urlPathEqualTo("/dpi/messages/in"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        StepVerifier.create(dpiClient.getMessages(new GetMessagesInput()))
            .expectErrorSatisfies(e -> assertThatIsConnectionReset(e))
            .verify();

        wireMock.verify(2, getRequestedFor(urlPathEqualTo("/dpi/messages/in")));
    }

    @Test
    void testMarkAsReadIsNotRetriedWhenConnectionResetBeforeResponse() {
        UUID uuid = UUID.randomUUID();
        String path = "/dpi/messages/in/%s/read".formatted(uuid);

        wireMock.stubFor(post(urlPathEqualTo(path))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        assertThatIsConnectionReset(catchThrowable(() -> dpiClient.markAsRead(uuid)));

        wireMock.verify(1, postRequestedFor(urlPathEqualTo(path)));
    }

    // SocketException("Connection reset") with the JDK (NIO) transport, e.g. on Windows, and
    // Errors.NativeIoException("recvAddress(..) failed: Connection reset by peer") with native epoll on Linux
    private static void assertThatIsConnectionReset(Throwable e) {
        assertThat(e).isInstanceOf(WebClientRequestException.class);
        assertThat(e.getCause())
            .isInstanceOf(IOException.class)
            .hasMessageContaining("Connection reset");
    }

    @Test
    void testGetCmsEncryptedAsiceRetriesOnceWhenConnectionClosedBeforeResponse() {
        UUID uuid = UUID.randomUUID();
        String path = "/dpi/downloadmessage/%s".formatted(uuid);
        byte[] bytes = new byte[1024 * 100];
        ThreadLocalRandom.current().nextBytes(bytes);

        wireMock.stubFor(get(urlPathEqualTo(path))
            .inScenario("premature close")
            .whenScenarioStateIs(Scenario.STARTED)
            .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE))
            .willSetStateTo("connection closed"));
        wireMock.stubFor(get(urlPathEqualTo(path))
            .inScenario("premature close")
            .whenScenarioStateIs("connection closed")
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_OCTET_STREAM_VALUE)
                .withBody(bytes)
            ));

        InMemoryWithTempFileFallbackResource cmsEncryptedAsice = dpiClient.getCmsEncryptedAsice(URI.create("http://localhost:8900" + path));

        assertThat(ResourceUtils.toByteArray(cmsEncryptedAsice)).isEqualTo(bytes);
        wireMock.verify(2, getRequestedFor(urlPathEqualTo(path)));
    }

    @Test
    void testMarkAsReadIsNotRetriedWhenConnectionClosedBeforeResponse() {
        UUID uuid = UUID.randomUUID();
        String path = "/dpi/messages/in/%s/read".formatted(uuid);

        wireMock.stubFor(post(urlPathEqualTo(path))
            .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE)));

        assertThatThrownBy(() -> dpiClient.markAsRead(uuid))
            .isInstanceOf(WebClientRequestException.class)
            .hasCauseInstanceOf(PrematureCloseException.class);

        wireMock.verify(1, postRequestedFor(urlPathEqualTo(path)));
    }

    @Test
    @SneakyThrows
    void testGetMessages() {
        given(uuidGenerator.generate())
            .willReturn("ff88849c-e281-4809-8555-7cd54952b916");

        String avsenderidentifikator = "123";
        String forretningsmelding = createReceiptJWT.createReceiptJWT(dpiMapper.readStandardBusinessDocument(digitalReadyForSendSbd), createLeveringskvittering);
        wireMock.stubFor(get(urlPathEqualTo("/dpi/messages/in"))
            .withQueryParam("avsenderidentifikator", equalTo(avsenderidentifikator))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .withBody(new JsonMapper().writeValueAsString(new Message()
                    .setForretningsmelding(forretningsmelding)
                    .setDownloadurl(URI.create("http://localhost:8900/dpi/downloadmessage/a9bc8498-13b1-4cef-9cf9-4873a03b484d"))
                ))
            ));

        StepVerifier.create(dpiClient.getMessages(new GetMessagesInput()
                .setSenderId(avsenderidentifikator)
            ))
            .recordWith(ArrayList::new)
            .thenConsumeWhile(x -> true)
            .consumeRecordedWith(elements -> assertThat(elements).hasSize(1)
                .first()
                .satisfies(receivedMessage -> {
                    assertThat(receivedMessage.getMessage().getForretningsmelding()).isEqualTo(forretningsmelding);
                    assertThat(receivedMessage.getMessage().getDownloadurl()).isEqualTo(URI.create("http://localhost:8900/dpi/downloadmessage/a9bc8498-13b1-4cef-9cf9-4873a03b484d"));
                })
            )
            .verifyComplete();

        wireMock.verify(getRequestedFor(urlPathEqualTo("/dpi/messages/in"))
            .withQueryParam("avsenderidentifikator", equalTo(avsenderidentifikator)));
    }

    @Test
    void testGetCmsEncryptedAsice() {
        UUID uuid = UUID.randomUUID();
        String path = "/dpi/downloadmessage/%s".formatted(uuid);
        byte[] bytes = new byte[1024 * 100];
        ThreadLocalRandom.current().nextBytes(bytes);

        wireMock.stubFor(get(urlPathEqualTo(path))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .withBody(bytes)
            ));

        InMemoryWithTempFileFallbackResource cmsEncryptedAsice = dpiClient.getCmsEncryptedAsice(URI.create("http://localhost:8900" + path));

        assertThat(cmsEncryptedAsice.contentLength()).isEqualTo(1024 * 100);
        assertThat(ResourceUtils.toByteArray(cmsEncryptedAsice)).isEqualTo(bytes);

        wireMock.verify(getRequestedFor(urlPathEqualTo(path)));
    }

    @Test
    void testMarkAsRead() {
        UUID uuid = UUID.randomUUID();
        String path = "/dpi/messages/in/%s/read".formatted(uuid);

        wireMock.stubFor(post(urlPathEqualTo(path))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            ));

        dpiClient.markAsRead(uuid);

        wireMock.verify(postRequestedFor(urlPathEqualTo(path)));
    }

    @SneakyThrows
    private void testSend(DpiTestInput input, Resource out) {
        MimeMultipart mimeMultipart = send(input, aResponse()
            .withStatus(200));
        assertThat(mimeMultipart.getCount()).isEqualTo(2);
        StandardBusinessDocument standardBusinessDocument = assertThatStandardBusinessDocumentIsCorrect(mimeMultipart.getBodyPart(0), out);
        assertThatParcelIsCorrect(standardBusinessDocument, mimeMultipart.getBodyPart(1));
    }

    @SneakyThrows
    private StandardBusinessDocument assertThatStandardBusinessDocumentIsCorrect(BodyPart sbdPart, Resource expectedSBD) {
        assertThat(sbdPart.getContentType()).isEqualTo("application/jwt");
        assertThat(sbdPart.getFileName()).isEqualTo("sbd.jwt");

        SharedByteArrayInputStream content = (SharedByteArrayInputStream) sbdPart.getContent();
        String jwt = IOUtils.toString(content, StandardCharsets.UTF_8);
        Payload payload = unpackJWT.getPayload(jwt);
        StandardBusinessDocument standardBusinessDocument = unpackStandardBusinessDocument.unpackStandardBusinessDocument(payload);

        String expected = IOUtils.toString(expectedSBD.getInputStream(), StandardCharsets.UTF_8);

        assertThatJson(payload.toString())
            .when(paths("standardBusinessDocument.%s.dokumentpakkefingeravtrykk.digestValue".formatted(standardBusinessDocument.getType())), then(Option.IGNORING_VALUES))
            .isEqualTo(expected);

        return standardBusinessDocument;
    }

    private MimeMultipart send(DpiTestInput input, ResponseDefinitionBuilder httpResponse) throws MessagingException {
        wireMock.stubFor(post(urlPathEqualTo("/dpi/messages/out"))
            .willReturn(httpResponse));

        Shipment shipment = shipmentFactory.getShipment(input);

        dpiClient.sendMessage(shipment);

        wireMock.verify(postRequestedFor(urlPathEqualTo("/token")));

        RequestPatternBuilder requestPattern = postRequestedFor(urlPathEqualTo("/dpi/messages/out"));
        wireMock.verify(requestPattern);

        LoggedRequest loggedRequest = getRecordedRequest(requestPattern);
        return getMimeMultipart(loggedRequest);
    }

    @SneakyThrows
    private void assertThatParcelIsCorrect(StandardBusinessDocument standardBusinessDocument, BodyPart cmsPart) {
        assertThat(cmsPart.getContentType()).isEqualTo("application/cms");
        assertThat(cmsPart.getFileName()).isEqualTo("asic.cms");

        SharedByteArrayInputStream content = (SharedByteArrayInputStream) cmsPart.getContent();
        Resource asic = decryptCMSDocument.decrypt(DecryptCMSDocument.Input.builder()
            .resource(new InputStreamResource(content))
            .keystoreHelper(serverKeystoreHelper)
            .build());

        Parcel parcel = getParcel(standardBusinessDocument, asic);
        assertThat(parcel.getMainDocument().getFilename()).isEqualTo("svada.pdf");
        assertThat(parcel.getMainDocument().getMimeType()).isEqualTo(MediaType.APPLICATION_PDF);
        assertThat(ResourceUtils.toByteArray(parcel.getMainDocument().getResource()))
            .isEqualTo(ResourceUtils.toByteArray(hoveddokument));
        assertThat(parcel.getAttachments()).hasSize(1);
        assertThat(parcel.getAttachments().getFirst().getFilename()).isEqualTo("bilde.png");
        assertThat(parcel.getAttachments().getFirst().getMimeType()).isEqualTo(MediaType.IMAGE_PNG);
        assertThat(ResourceUtils.toByteArray(parcel.getAttachments().getFirst().getResource()))
            .isEqualTo(ResourceUtils.toByteArray(vedlegg));
    }

    @SneakyThrows
    private Parcel getParcel(StandardBusinessDocument standardBusinessDocument, Resource asic) {
        return parcelParser.parse(
            standardBusinessDocument.getStandardBusinessDocumentHeader().getDocumentIdentification().getInstanceIdentifier(),
            asic);
    }

    private MimeMultipart getMimeMultipart(LoggedRequest loggedRequest) throws MessagingException {
        String contentTypeValue = loggedRequest.getHeader(HttpHeaders.CONTENT_TYPE);
        MediaType contentType = MediaType.parseMediaType(contentTypeValue);
        return new MimeMultipart(new ByteArrayDataSource(loggedRequest.getBody(), contentType.getType() + "/" + contentType.getSubtype()));
    }

    private LoggedRequest getRecordedRequest(RequestPatternBuilder requestPattern) {
        List<LoggedRequest> recordedRequests = wireMock.findAll(requestPattern);
        assertThat(recordedRequests).hasSize(1);
        return recordedRequests.getFirst();
    }

    @Test
    void verifyLombokChainingMagic() {

        // Verify that Lombok's @Accessors(chain = true) works correctly on the BusinessMessage and its subclasses
        // and that the setters return the correct type for chaining.  Since we don't have the @Accessors annotation
        // this lombok feature is enabled using a global lombok.config file.

        var d = new Digital();
        assertThat(d).isInstanceOf(BusinessMessage.class);
        assertThat(d).isInstanceOf(AvsenderHolder.class);
        assertThat(d).isInstanceOf(PersonmottakerHolder.class);
        assertThat(d).isInstanceOf(DokumentpakkefingeravtrykkHolder.class);
        assertThat(d).isInstanceOf(MaskinportentokenHolder.class);

        var bm = d.setMaskinportentoken("token");
        assertThat(bm).isInstanceOf(Digital.class);
        assertThat(bm).isInstanceOf(BusinessMessage.class);
        assertThat(bm).isSameAs(d);

    }

}
