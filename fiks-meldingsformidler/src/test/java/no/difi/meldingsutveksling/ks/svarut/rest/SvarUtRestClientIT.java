package no.difi.meldingsutveksling.ks.svarut.rest;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.http.Request;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.OptionalCryptoMessagePersister;
import no.difi.meldingsutveksling.arkivmelding.ArkivmeldingUtil;
import no.difi.meldingsutveksling.config.FiksConfig;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.ks.svarut.ForsendelseStatus;
import no.difi.meldingsutveksling.ks.svarut.SvarUtServiceException;
import no.difi.meldingsutveksling.nextmove.ArkivmeldingMessage;
import no.difi.meldingsutveksling.nextmove.BusinessMessageFile;
import no.difi.meldingsutveksling.nextmove.DpfSettings;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.serviceregistry.ServiceRegistryLookup;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.BrregPostadresse;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.EntityType;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.InfoRecord;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.meldingsutveksling.status.MessageStatusFactory;
import no.difi.move.common.dokumentpakking.CreateCMSDocument;
import no.difi.move.common.io.pipe.PipeResource;
import no.difi.move.common.io.pipe.Plumber;
import no.difi.move.common.io.pipe.Reject;
import no.ks.fiks.svarut.forsendelse.status.model.v3.ForsendelseStatus.Status;
import no.ks.svarut.klient.SvarUtKlientException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.task.SimpleAsyncTaskExecutor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Tester REST-integrasjonen mot SvarUt (difi.move.fiks.ut.type=rest) med de ekte
 * klientene fra fiks-svarut-klient mot en WireMock-server, slik at endringer i
 * klientbiblioteket (HTTP-kall, JSON-format, Jetty/Jackson-versjoner) fanges av CI.
 */
class SvarUtRestClientIT {

    private static final UUID KONTO_ID = UUID.fromString("5c3a7f6e-3a44-4b2b-8a3b-0e6f7c1d2e3f");
    private static final String MESSAGE_ID = "0b6bb8f1-5f3f-4d6b-9b0e-2b8a5d3c1e7a";
    private static final String SENDER = "910075918";
    private static final String ON_BEHALF_OF = "991825827";
    private static final UUID ON_BEHALF_OF_KONTO_ID = UUID.fromString("8d1e2f3a-4b5c-4d6e-9f70-8192a3b4c5d6");
    private static final String RECEIVER = "910076787";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Plumber PLUMBER = new Plumber(new SimpleAsyncTaskExecutor());

    @RegisterExtension
    static WireMockExtension wireMock = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    private SvarUtRestClient client;
    private final OptionalCryptoMessagePersister persister = mock(OptionalCryptoMessagePersister.class);
    private final CreateCMSDocument createCMSDocument = mock(CreateCMSDocument.class);
    private final ServiceRegistryLookup serviceRegistry = mock(ServiceRegistryLookup.class);
    private final GetSvarUtMaskinportenToken getSvarUtMaskinportenToken = mock(GetSvarUtMaskinportenToken.class);

    @BeforeEach
    void setUp() throws Exception {
        IntegrasjonspunktProperties properties = new IntegrasjonspunktProperties();
        FiksConfig fiks = new FiksConfig();
        fiks.getUt().setKonteringsKode("kontering");
        fiks.getUt().setEkskluderesFraPrint(Set.of("txt"));
        fiks.getUt().getRest().setEndpointUrl(URI.create(wireMock.baseUrl()).toURL());
        fiks.getUt().getRest().setKontoId(KONTO_ID.toString());
        fiks.getUt().getRest().setIntegrasjonId("integrasjon-id");
        fiks.getUt().getRest().setIntegrasjonPassord("integrasjon-passord");
        fiks.getUt().getRest().getPaaVegneAv().put(ON_BEHALF_OF, new FiksConfig.SvarUt.RestPaaVegneAv()
            .setKontoId(ON_BEHALF_OF_KONTO_ID.toString())
            .setIntegrasjonId("annen-integrasjon-id")
            .setIntegrasjonPassord("annet-integrasjon-passord"));
        properties.setFiks(fiks);
        properties.setOrg(new IntegrasjonspunktProperties.Organization().setNumber(SENDER));

        given(getSvarUtMaskinportenToken.createMaskinportenToken(null)).willReturn("maskinporten-token");
        given(getSvarUtMaskinportenToken.createMaskinportenToken(ON_BEHALF_OF)).willReturn("delegert-maskinporten-token");
        given(persister.read(MESSAGE_ID, "arkivmelding.xml")).willReturn(new ClassPathResource("svarut-rest/arkivmelding.xml"));
        given(persister.read(MESSAGE_ID, "hoveddokument.pdf")).willReturn(resource("PDF-innhold"));
        given(persister.read(MESSAGE_ID, "vedlegg.txt")).willReturn(resource("TXT-innhold"));
        given(createCMSDocument.encrypt(any(CreateCMSDocument.Input.class), any(Reject.class)))
            .willAnswer(i -> encrypted(i.getArgument(0, CreateCMSDocument.Input.class).getResource(), i.getArgument(1, Reject.class)));
        given(serviceRegistry.getInfoRecord(RECEIVER)).willReturn(new InfoRecord(RECEIVER, "Mottaker kommune", new EntityType("Organisasjonsledd", "ORGL"),
            new BrregPostadresse("Mottakervegen 1", "5000", "Bergen", "Norge")));

        // Ingen forsendelse fra et tidligere forsøk, med mindre testen sier noe annet
        wireMock.stubFor(get(urlPathMatching("/api/v2/kontoer/[^/]+/forsendelser"))
            .willReturn(okJson("{\"forsendelseIds\": []}")));

        SvarUtRestConfiguration config = new SvarUtRestConfiguration(properties);
        ClientContext clientContext = config.clientContext(config.svarUtRestAccounts());
        var authenticationStrategy = config.integrasjonspunktAuthenticationStrategy(clientContext, getSvarUtMaskinportenToken);
        var httpConfiguration = config.httpConfiguration();
        client = config.svarUtRestClient(
            config.sendKlientV3(authenticationStrategy, httpConfiguration),
            config.fiksRestMapper(serviceRegistry, persister, createCMSDocument, new ArkivmeldingUtil(), () -> null),
            clientContext,
            config.typerKlientV2(authenticationStrategy, httpConfiguration),
            config.statusKlientV3(authenticationStrategy, httpConfiguration),
            config.eksternRefKlientV2(authenticationStrategy, httpConfiguration),
            config.fiksRestStatusMapper(new MessageStatusFactory(Clock.systemUTC())));
    }

    @Test
    void sendMessage_postsForsendelseAndDocumentsAsMultipart() throws Exception {
        UUID forsendelseId = UUID.randomUUID();
        wireMock.stubFor(post(sendPath())
            .willReturn(okJson("{\"id\":\"%s\"}".formatted(forsendelseId))));

        String result = client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class));

        assertThat(result).isEqualTo(forsendelseId.toString());
        wireMock.verify(1, postRequestedFor(urlEqualTo(sendPath()))
            .withHeader("Authorization", equalTo("Bearer maskinporten-token"))
            .withHeader("IntegrasjonId", equalTo("integrasjon-id"))
            .withHeader("IntegrasjonPassord", equalTo("integrasjon-passord")));

        LoggedRequest request = wireMock.getAllServeEvents().getFirst().getRequest();
        assertThat(request.isMultipart()).isTrue();
        // Hele JSON-dokumentet sammenlignes, slik at endrede feltnavn eller formater i klientbiblioteket oppdages
        assertThat(OBJECT_MAPPER.readTree(request.getPart("forsendelse").getBody().asString()))
            .isEqualTo(OBJECT_MAPPER.readTree(new ClassPathResource("svarut-rest/forsendelse.json").getInputStream()));

        var hoveddokument = request.getPart("filer_0");
        assertThat(hoveddokument.getHeader("Content-Disposition").firstValue()).contains("filename=\"hoveddokument.pdf\"");
        assertThat(hoveddokument.getHeader("Content-Type").firstValue()).isEqualTo("application/pdf");
        assertThat(hoveddokument.getBody().asString()).isEqualTo("PDF-innhold");

        var vedlegg = request.getPart("filer_1");
        assertThat(vedlegg.getHeader("Content-Disposition").firstValue()).contains("filename=\"vedlegg.txt\"");
        assertThat(vedlegg.getHeader("Content-Type").firstValue()).isEqualTo("text/plain");
        assertThat(vedlegg.getBody().asString()).isEqualTo("TXT-innhold");
    }

    @Test
    void sendMessage_noEarlierForsendelse_looksUpEksternRefBeforeSending() {
        UUID forsendelseId = UUID.randomUUID();
        wireMock.stubFor(post(sendPath())
            .willReturn(okJson("{\"id\":\"%s\"}".formatted(forsendelseId))));

        String result = client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class));

        assertThat(result).isEqualTo(forsendelseId.toString());
        wireMock.verify(1, getRequestedFor(urlEqualTo(eksternRefPath(KONTO_ID)))
            .withHeader("Authorization", equalTo("Bearer maskinporten-token"))
            .withHeader("IntegrasjonId", equalTo("integrasjon-id")));
        wireMock.verify(0, postRequestedFor(urlEqualTo(statusPath(KONTO_ID))));
        wireMock.verify(1, postRequestedFor(urlEqualTo(sendPath())));
        // Oppslaget kommer før sendingen. getAllServeEvents har den siste først.
        assertThat(wireMock.getAllServeEvents()).extracting(e -> e.getRequest().getUrl())
            .containsExactly(sendPath(), eksternRefPath(KONTO_ID));
    }

    /**
     * Svaret på et tidligere forsøk gikk tapt etter at SvarUt tok imot forsendelsen. Over REST lager SvarUt en ny
     * forsendelse for hvert forsøk, så et nytt forsøk ville gitt mottakeren forsendelsen to ganger.
     */
    @ParameterizedTest
    @EnumSource(value = Status.class, mode = EnumSource.Mode.EXCLUDE, names = {"AVVIST", "FEILET_UNDER_MOTTAK", "IKKE_LEVERT", "SLETTET"})
    void sendMessage_earlierForsendelseReceived_returnsItsIdWithoutSending(Status status) {
        UUID earlier = UUID.randomUUID();
        stubEksternRef(KONTO_ID, earlier);
        stubStatuser(KONTO_ID, "{\"id\": \"%s\", \"sisteStatusEndring\": \"2026-12-21T09:00:00+01:00\", \"status\": \"%s\"}".formatted(earlier, status.getValue()));
        Reject reject = mock(Reject.class);

        String result = client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), reject);

        assertThat(result).isEqualTo(earlier.toString());
        wireMock.verify(0, postRequestedFor(urlEqualTo(sendPath())));
        wireMock.verify(postRequestedFor(urlEqualTo(statusPath(KONTO_ID)))
            .withRequestBody(equalToJson("{\"id\": [\"%s\"]}".formatted(earlier))));
        verifyNoInteractions(createCMSDocument, reject);
    }

    @ParameterizedTest
    @ValueSource(strings = {"AVVIST", "FEILET_UNDER_MOTTAK", "IKKE_LEVERT", "SLETTET"})
    void sendMessage_earlierForsendelseNotReceived_sendsAgain(String status) {
        UUID earlier = UUID.randomUUID();
        UUID forsendelseId = UUID.randomUUID();
        stubEksternRef(KONTO_ID, earlier);
        stubStatuser(KONTO_ID, "{\"id\": \"%s\", \"sisteStatusEndring\": \"2026-12-21T09:00:00+01:00\", \"status\": \"%s\"}".formatted(earlier, status));
        wireMock.stubFor(post(sendPath())
            .willReturn(okJson("{\"id\":\"%s\"}".formatted(forsendelseId))));

        String result = client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class));

        assertThat(result).isEqualTo(forsendelseId.toString());
        wireMock.verify(1, postRequestedFor(urlEqualTo(sendPath())));
    }

    @Test
    void sendMessage_severalEarlierForsendelser_returnsTheOneReceived() {
        UUID avvist = UUID.randomUUID();
        UUID mottatt = UUID.randomUUID();
        stubEksternRef(KONTO_ID, avvist, mottatt);
        stubStatuser(KONTO_ID,
            "{\"id\": \"%s\", \"sisteStatusEndring\": \"2026-12-21T09:00:00+01:00\", \"status\": \"AVVIST\"}".formatted(avvist),
            "{\"id\": \"%s\", \"sisteStatusEndring\": \"2026-12-21T09:05:00+01:00\", \"status\": \"MOTTATT\"}".formatted(mottatt));

        String result = client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class));

        assertThat(result).isEqualTo(mottatt.toString());
        wireMock.verify(0, postRequestedFor(urlEqualTo(sendPath())));
    }

    /**
     * SvarUt har en forsendelse med meldingens messageId, men sier ikke om den er tatt imot. Den kan være levert, så
     * meldingen sendes ikke, men forsøkes på nytt.
     */
    @Test
    void sendMessage_earlierForsendelseWithoutStatus_failsSoThatItIsRetried() {
        UUID earlier = UUID.randomUUID();
        stubEksternRef(KONTO_ID, earlier);
        stubStatuser(KONTO_ID);

        assertThatExceptionOfType(SvarUtServiceException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)))
            .isNotInstanceOf(QueueInterruptException.class)
            .withMessageContaining(earlier.toString());
        wireMock.verify(0, postRequestedFor(urlEqualTo(sendPath())));
        verifyNoInteractions(createCMSDocument);
    }

    @Test
    void sendMessage_statusLookupFails_failsSoThatItIsRetried() {
        stubEksternRef(KONTO_ID, UUID.randomUUID());
        wireMock.stubFor(post(statusPath(KONTO_ID))
            .willReturn(aResponse()
                .withStatus(503)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"status\": 503, \"message\": \"Prøv igjen senere\"}")));

        assertThatExceptionOfType(SvarUtKlientException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)));
        wireMock.verify(0, postRequestedFor(urlEqualTo(sendPath())));
    }

    /**
     * Kan ikke oppslaget brukes, f.eks. fordi integrasjonen ikke har tilgang til det, skal det ikke stoppe sendingen.
     * Meldingen sendes som før sjekken kom.
     */
    @ParameterizedTest
    @ValueSource(ints = {400, 403, 404})
    void sendMessage_eksternRefLookupUnavailable_sendsAnyway(int status) {
        UUID forsendelseId = UUID.randomUUID();
        stubEksternRefError(aResponse()
            .withStatus(status)
            .withHeader("Content-Type", "application/json")
            .withBody("{\"status\": %d, \"message\": \"Feil\"}".formatted(status)));
        wireMock.stubFor(post(sendPath())
            .willReturn(okJson("{\"id\":\"%s\"}".formatted(forsendelseId))));

        String result = client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class));

        assertThat(result).isEqualTo(forsendelseId.toString());
        wireMock.verify(1, postRequestedFor(urlEqualTo(sendPath())));
    }

    /**
     * SvarUt kan ha tatt imot et tidligere forsøk selv om oppslaget feiler, f.eks. når SvarUt er overbelastet. Meldingen
     * sendes ikke, men forsøkes på nytt.
     */
    @ParameterizedTest
    @ValueSource(ints = {401, 429, 500, 503})
    void sendMessage_eksternRefLookupFails_failsSoThatItIsRetried(int status) {
        stubEksternRefError(aResponse()
            .withStatus(status)
            .withHeader("Content-Type", "application/json")
            // Jetty krever WWW-Authenticate ved 401
            .withHeader("WWW-Authenticate", "Bearer")
            .withBody("{\"status\": %d, \"message\": \"Prøv igjen senere\"}".formatted(status)));

        assertThatExceptionOfType(SvarUtKlientException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)))
            .isNotInstanceOf(QueueInterruptException.class);
        wireMock.verify(0, postRequestedFor(urlEqualTo(sendPath())));
        verifyNoInteractions(createCMSDocument);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{\"uventet\": true}"})
    void sendMessage_eksternRefLookupFailsWithoutStatusInBody_failsSoThatItIsRetried(String body) {
        stubEksternRefError(aResponse()
            .withStatus(502)
            .withBody(body));

        assertThatExceptionOfType(SvarUtKlientException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)))
            .satisfies(e -> assertThat(e.getErrorMessage().getStatus()).isNull());
        wireMock.verify(0, postRequestedFor(urlEqualTo(sendPath())));
    }

    @Test
    void sendMessage_eksternRefLookupFailsWithHtml_failsSoThatItIsRetried() {
        stubEksternRefError(aResponse()
            .withStatus(502)
            .withHeader("Content-Type", "text/html")
            .withBody("<html><body>502 Bad Gateway</body></html>"));

        assertThatExceptionOfType(RuntimeException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)))
            .withMessageContaining("Uventet feil")
            .withMessageContaining("502 Bad Gateway")
            .isNotInstanceOf(QueueInterruptException.class);
        wireMock.verify(0, postRequestedFor(urlEqualTo(sendPath())));
    }

    @Test
    void sendMessage_earlierForsendelseNotReceivedAndOneWithoutStatus_failsSoThatItIsRetried() {
        UUID avvist = UUID.randomUUID();
        UUID utenStatus = UUID.randomUUID();
        stubEksternRef(KONTO_ID, avvist, utenStatus);
        stubStatuser(KONTO_ID, "{\"id\": \"%s\", \"sisteStatusEndring\": \"2026-12-21T09:00:00+01:00\", \"status\": \"AVVIST\"}".formatted(avvist));

        assertThatExceptionOfType(SvarUtServiceException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)))
            .withMessageContaining(utenStatus.toString())
            .withMessageNotContaining(avvist.toString());
        wireMock.verify(0, postRequestedFor(urlEqualTo(sendPath())));
    }

    /**
     * En status som SvarUt-klienten ikke kjenner, kan bety at forsendelsen er tatt imot. Meldingen sendes ikke.
     */
    @Test
    void sendMessage_earlierForsendelseWithUnknownStatus_failsWithoutSending() {
        UUID earlier = UUID.randomUUID();
        stubEksternRef(KONTO_ID, earlier);
        stubStatuser(KONTO_ID, "{\"id\": \"%s\", \"sisteStatusEndring\": \"2026-12-21T09:00:00+01:00\", \"status\": \"NY_STATUS\"}".formatted(earlier));

        // Jackson-feilen er en sjekket IOException som Kotlin-klienten kaster videre
        assertThatThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)))
            .hasMessageContaining("NY_STATUS")
            .isNotInstanceOf(QueueInterruptException.class);
        wireMock.verify(0, postRequestedFor(urlEqualTo(sendPath())));
    }

    private static void stubEksternRefError(com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder response) {
        wireMock.stubFor(get(urlPathEqualTo("/api/v2/kontoer/%s/forsendelser".formatted(KONTO_ID)))
            .willReturn(response));
    }

    @Test
    void sendMessage_onBehalfOf_looksUpEksternRefInTheirKonto() {
        UUID earlier = UUID.randomUUID();
        stubEksternRef(ON_BEHALF_OF_KONTO_ID, earlier);
        stubStatuser(ON_BEHALF_OF_KONTO_ID, "{\"id\": \"%s\", \"sisteStatusEndring\": \"2026-12-21T09:00:00+01:00\", \"status\": \"MOTTATT\"}".formatted(earlier));

        String result = client.sendMessage(MESSAGE_ID, message(ON_BEHALF_OF), mock(X509Certificate.class), mock(Reject.class));

        assertThat(result).isEqualTo(earlier.toString());
        wireMock.verify(getRequestedFor(urlEqualTo(eksternRefPath(ON_BEHALF_OF_KONTO_ID)))
            .withHeader("Authorization", equalTo("Bearer delegert-maskinporten-token"))
            .withHeader("IntegrasjonId", equalTo("annen-integrasjon-id")));
        wireMock.verify(postRequestedFor(urlEqualTo(statusPath(ON_BEHALF_OF_KONTO_ID)))
            .withHeader("Authorization", equalTo("Bearer delegert-maskinporten-token")));
        wireMock.verify(0, postRequestedFor(urlEqualTo(sendPath(ON_BEHALF_OF_KONTO_ID))));
    }

    private static void stubEksternRef(UUID kontoId, UUID... forsendelseIds) {
        wireMock.stubFor(get(urlEqualTo(eksternRefPath(kontoId)))
            .willReturn(okJson("{\"forsendelseIds\": [%s]}".formatted(Arrays.stream(forsendelseIds)
                .map(id -> "\"" + id + "\"")
                .collect(Collectors.joining(", "))))));
    }

    private static void stubStatuser(UUID kontoId, String... statuser) {
        wireMock.stubFor(post(statusPath(kontoId))
            .willReturn(okJson("{\"statuser\": [%s]}".formatted(String.join(", ", statuser)))));
    }

    private static String eksternRefPath(UUID kontoId) {
        return "/api/v2/kontoer/%s/forsendelser?eksternRef=%s".formatted(kontoId, MESSAGE_ID);
    }

    private static String statusPath(UUID kontoId) {
        return "/api/v3/kontoer/%s/forsendelser/status/sok".formatted(kontoId);
    }

    /**
     * SvarUt-klienten slår opp innholdet per filnavn. Ble filen tatt med to ganger, ble samme stream lagt inn som to
     * deler, og den andre feilet med "Pipe closed" fordi den første hadde lest og lukket den.
     */
    @Test
    void sendMessage_fileReferencedFromSeveralDokumentobjekt_sendsItOnce() throws Exception {
        String arkivmelding = new ClassPathResource("svarut-rest/arkivmelding.xml").getContentAsString(StandardCharsets.UTF_8);
        String hoveddokumentObjekt = arkivmelding.replaceFirst("(?s).*(<dokumentobjekt>(?:(?!</dokumentobjekt>).)*hoveddokument\\.pdf.*?</dokumentobjekt>).*", "$1");
        // Vedlegget står først i arkivmeldingen, og viser også til hoveddokumentet
        given(persister.read(MESSAGE_ID, "arkivmelding.xml"))
            .willReturn(resource(arkivmelding.replaceFirst("</dokumentobjekt>", "</dokumentobjekt>" + hoveddokumentObjekt)));
        wireMock.stubFor(post(sendPath())
            .willReturn(okJson("{\"id\":\"%s\"}".formatted(UUID.randomUUID()))));
        Reject reject = mock(Reject.class);

        client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), reject);

        LoggedRequest request = wireMock.getAllServeEvents().getFirst().getRequest();
        assertThat(request.getParts()).extracting(Request.Part::getName).containsExactly("forsendelse", "filer_0", "filer_1");
        assertThat(request.getPart("filer_0").getBody().asString()).isEqualTo("PDF-innhold");
        assertThat(request.getPart("filer_1").getBody().asString()).isEqualTo("TXT-innhold");
        verifyNoInteractions(reject);
    }

    /**
     * En fil som ikke sendes, f.eks. arkivmelding.xml, ble kryptert uten å bli lest. Var den større enn pipen, feilet
     * krypteringen når den ble lukket, og feilen ble avvist selv om SvarUt hadde tatt imot forsendelsen.
     */
    @Test
    void sendMessage_filesNotInForsendelse_areNotEncrypted() throws Exception {
        given(persister.read(MESSAGE_ID, "ikke-referert.pdf")).willReturn(resource("x".repeat(100_000)));
        wireMock.stubFor(post(sendPath())
            .willReturn(okJson("{\"id\":\"%s\"}".formatted(UUID.randomUUID()))));
        Reject reject = mock(Reject.class);
        NextMoveOutMessage message = message();
        message.setFiles(Set.of(
            file("arkivmelding.xml", "application/xml"),
            file("hoveddokument.pdf", "application/pdf"),
            file("vedlegg.txt", "text/plain"),
            file("ikke-referert.pdf", "application/pdf")));

        client.sendMessage(MESSAGE_ID, message, mock(X509Certificate.class), reject);

        then(createCMSDocument).should(times(2)).encrypt(any(CreateCMSDocument.Input.class), any(Reject.class));
        then(persister).should(never()).read(MESSAGE_ID, "ikke-referert.pdf");
        verifyNoInteractions(reject);
    }

    @Test
    void sendMessage_encryptionFails_failsWithThatError() throws Exception {
        given(persister.read(MESSAGE_ID, "hoveddokument.pdf")).willReturn(new ByteArrayResource(new byte[0]) {
            @Override
            public InputStream getInputStream() {
                throw new IllegalStateException("Kryptering feilet");
            }
        });
        wireMock.stubFor(post(sendPath())
            .willReturn(okJson("{\"id\":\"%s\"}".formatted(UUID.randomUUID()))));
        Reject reject = mock(Reject.class);

        assertThatThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), reject))
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage("Kryptering feilet");
        verifyNoInteractions(reject);
    }

    /**
     * Et dokument som er delvis sendt når krypteringen feiler, skal ikke bli sendt avkortet.
     */
    @Test
    void sendMessage_encryptionFailsAfterPartOfDocument_failsWithThatError() throws Exception {
        given(persister.read(MESSAGE_ID, "hoveddokument.pdf")).willReturn(new ByteArrayResource(new byte[0]) {
            @Override
            public InputStream getInputStream() {
                // Mer enn pipen rommer, slik at Jetty har begynt å sende dokumentet
                return new SequenceInputStream(new ByteArrayInputStream(new byte[100_000]), new InputStream() {
                    @Override
                    public int read() throws IOException {
                        throw new IOException("Kryptering feilet underveis");
                    }
                });
            }
        });
        wireMock.stubFor(post(sendPath())
            .willReturn(okJson("{\"id\":\"%s\"}".formatted(UUID.randomUUID()))));
        Reject reject = mock(Reject.class);

        assertThatThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), reject))
            .hasRootCauseInstanceOf(IOException.class)
            .hasRootCauseMessage("Kryptering feilet underveis");
        verifyNoInteractions(reject);
    }

    @Test
    void sendMessage_receiverWithoutPostadresse_sendsDefaultAddress() throws Exception {
        given(serviceRegistry.getInfoRecord(RECEIVER)).willReturn(new InfoRecord(RECEIVER, "Mottaker kommune", new EntityType("Organisasjonsledd", "ORGL"), null));

        assertThat(sendAndGetMottakerAdresse()).isEqualTo(OBJECT_MAPPER.readTree("""
            {"adresselinje1": "Mottaker kommune", "adresselinje2": null, "adresselinje3": null,
             "postnummer": "0192", "poststed": "Oslo", "landkode": null}
            """));
    }

    @Test
    void sendMessage_receiverWithBlankPostadresse_sendsDefaultAddress() throws Exception {
        given(serviceRegistry.getInfoRecord(RECEIVER)).willReturn(new InfoRecord(RECEIVER, "Mottaker kommune", new EntityType("Organisasjonsledd", "ORGL"),
            new BrregPostadresse("", "", " ", null)));

        assertThat(sendAndGetMottakerAdresse()).isEqualTo(OBJECT_MAPPER.readTree("""
            {"adresselinje1": "Mottaker kommune", "adresselinje2": null, "adresselinje3": null,
             "postnummer": "0192", "poststed": "Oslo", "landkode": null}
            """));
    }

    @Test
    void sendMessage_receiverWithTooLongPostadresse_splitsAddressOverAdresselinjer() throws Exception {
        String adresse = "Avdeling for veldig lange adresser og enda lengre navn på bygninger, Mottakervegen 1";
        given(serviceRegistry.getInfoRecord(RECEIVER)).willReturn(new InfoRecord(RECEIVER, "Mottaker kommune", new EntityType("Organisasjonsledd", "ORGL"),
            new BrregPostadresse(adresse, "5000", "Bergen", "Norge")));

        assertThat(sendAndGetMottakerAdresse()).isEqualTo(OBJECT_MAPPER.readTree("""
            {"adresselinje1": "Avdeling for veldig lange adresser og enda lengre navn på bygninger,",
             "adresselinje2": "Mottakervegen 1", "adresselinje3": null,
             "postnummer": "5000", "poststed": "Bergen", "landkode": null}
            """));
    }

    @Test
    void sendMessage_avsenderWithSeveralPostadresser_sendsThemAsAdresselinjer() throws Exception {
        givenArkivmeldingWithKorrespondansepart("""
            <korrespondansepart>
                <korrespondanseparttype>Avsender</korrespondanseparttype>
                <korrespondansepartNavn>Oslo kommune</korrespondansepartNavn>
                <postadresse>Byrådsavdeling for finans</postadresse>
                <postadresse>Postboks 1</postadresse>
                <postnummer>0037</postnummer>
                <poststed>Oslo</poststed>
            </korrespondansepart>
            """);

        assertThat(sendAndGetForsendelse().path("svarSendesTil").path("adresse")).isEqualTo(OBJECT_MAPPER.readTree("""
            {"adresselinje1": "Byrådsavdeling for finans", "adresselinje2": "Postboks 1", "adresselinje3": null,
             "postnummer": "0037", "poststed": "Oslo", "landkode": null}
            """));
    }

    @Test
    void sendMessage_avsenderWithBlankPostadresse_sendsDefaultAddress() throws Exception {
        givenArkivmeldingWithKorrespondansepart("""
            <korrespondansepart>
                <korrespondanseparttype>Avsender</korrespondanseparttype>
                <korrespondansepartNavn>Oslo kommune</korrespondansepartNavn>
                <postadresse> </postadresse>
                <postnummer></postnummer>
                <poststed> </poststed>
            </korrespondansepart>
            """);

        assertThat(sendAndGetForsendelse().path("svarSendesTil").path("adresse")).isEqualTo(OBJECT_MAPPER.readTree("""
            {"adresselinje1": "Oslo kommune", "adresselinje2": null, "adresselinje3": null,
             "postnummer": "0192", "poststed": "Oslo", "landkode": null}
            """));
    }

    @Test
    void sendMessage_noAvsenderAndSenderWithoutPostadresse_sendsDefaultAddress() throws Exception {
        givenArkivmeldingWithKorrespondansepart("");
        given(serviceRegistry.getInfoRecord(SENDER)).willReturn(new InfoRecord(SENDER, "Avsender kommune", new EntityType("Organisasjonsledd", "ORGL"), null));

        JsonNode svarSendesTil = sendAndGetForsendelse().path("svarSendesTil");

        assertThat(svarSendesTil.path("navn").asText()).isEqualTo("Avsender kommune");
        assertThat(svarSendesTil.path("digitalId").asText()).isEqualTo(SENDER);
        assertThat(svarSendesTil.path("adresse")).isEqualTo(OBJECT_MAPPER.readTree("""
            {"adresselinje1": "Avsender kommune", "adresselinje2": null, "adresselinje3": null,
             "postnummer": "0192", "poststed": "Oslo", "landkode": null}
            """));
    }

    private void givenArkivmeldingWithKorrespondansepart(String korrespondansepart) throws Exception {
        String arkivmelding = new ClassPathResource("svarut-rest/arkivmelding.xml").getContentAsString(StandardCharsets.UTF_8)
            .replaceFirst("(?s)<korrespondansepart>.*</korrespondansepart>", korrespondansepart);
        given(persister.read(MESSAGE_ID, "arkivmelding.xml")).willReturn(resource(arkivmelding));
    }

    private JsonNode sendAndGetMottakerAdresse() throws Exception {
        return sendAndGetForsendelse().path("mottaker").path("adresse");
    }

    private JsonNode sendAndGetForsendelse() throws Exception {
        wireMock.stubFor(post(sendPath())
            .willReturn(okJson("{\"id\":\"%s\"}".formatted(UUID.randomUUID()))));

        client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class));

        LoggedRequest request = wireMock.getAllServeEvents().getFirst().getRequest();
        return OBJECT_MAPPER.readTree(request.getPart("forsendelse").getBody().asString());
    }

    @Test
    void sendMessage_debugEnabled_logsForsendelseAsSentToSvarUt() throws Exception {
        wireMock.stubFor(post(sendPath())
            .willReturn(okJson("{\"id\":\"%s\"}".formatted(UUID.randomUUID()))));
        Logger logger = (Logger) LoggerFactory.getLogger(SvarUtRestClient.FORSENDELSE_LOGGER_NAME);
        Level originalLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);

        try {
            client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class));
        } finally {
            logger.setLevel(originalLevel);
            logger.detachAppender(appender);
        }

        assertThat(appender.list).hasSize(2);

        // Arkivmeldingen logges først, som avsender leverte den
        ILoggingEvent arkivmeldingEvent = appender.list.getFirst();
        assertThat(arkivmeldingEvent.getLevel()).isEqualTo(Level.DEBUG);
        assertThat(arkivmeldingEvent.getArgumentArray()[0]).isEqualTo(MESSAGE_ID);
        assertThat(arkivmeldingEvent.getArgumentArray()[1])
            .isEqualTo(new ClassPathResource("svarut-rest/arkivmelding.xml").getContentAsString(StandardCharsets.UTF_8));
        assertThat(arkivmeldingEvent.getFormattedMessage()).doesNotContain("PDF-innhold", "TXT-innhold");

        ILoggingEvent event = appender.list.get(1);
        assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
        assertThat(event.getArgumentArray()[0]).isEqualTo(MESSAGE_ID);
        // Det som logges skal være det samme som sendes til SvarUt
        LoggedRequest request = wireMock.getAllServeEvents().getFirst().getRequest();
        assertThat(OBJECT_MAPPER.readTree((String) event.getArgumentArray()[1]))
            .isEqualTo(OBJECT_MAPPER.readTree(request.getPart("forsendelse").getBody().asString()));
        assertThat(event.getFormattedMessage()).doesNotContain("PDF-innhold", "TXT-innhold");
    }

    @Test
    void sendMessage_debugEnabled_failingArkivmeldingLogDoesNotStopSending() throws Exception {
        UUID forsendelseId = UUID.randomUUID();
        wireMock.stubFor(post(sendPath())
            .willReturn(okJson("{\"id\":\"%s\"}".formatted(forsendelseId))));
        // Arkivmeldingen leses først for loggingen, deretter for kryptering av vedlegget og for mappingen
        given(persister.read(MESSAGE_ID, "arkivmelding.xml"))
            .willThrow(new IOException("read failed"))
            .willReturn(new ClassPathResource("svarut-rest/arkivmelding.xml"), new ClassPathResource("svarut-rest/arkivmelding.xml"));
        Logger logger = (Logger) LoggerFactory.getLogger(SvarUtRestClient.FORSENDELSE_LOGGER_NAME);
        Level originalLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);

        try {
            assertThat(client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)))
                .isEqualTo(forsendelseId.toString());
        } finally {
            logger.setLevel(originalLevel);
            logger.detachAppender(appender);
        }

        // Bare forsendelsen er logget
        assertThat(appender.list).singleElement()
            .satisfies(e -> assertThat(e.getMessage()).startsWith("Sending forsendelse to SvarUt"));
    }

    @Test
    void sendMessage_debugEnabled_logsArkivmeldingWhenMappingFails() throws Exception {
        given(serviceRegistry.getInfoRecord(RECEIVER)).willThrow(new IllegalStateException("mapping failed"));
        Logger logger = (Logger) LoggerFactory.getLogger(SvarUtRestClient.FORSENDELSE_LOGGER_NAME);
        Level originalLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);

        try {
            assertThatExceptionOfType(IllegalStateException.class)
                .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)));
        } finally {
            logger.setLevel(originalLevel);
            logger.detachAppender(appender);
        }

        assertThat(appender.list).singleElement()
            .satisfies(e -> assertThat(e.getArgumentArray()[1])
                .isEqualTo(new ClassPathResource("svarut-rest/arkivmelding.xml").getContentAsString(StandardCharsets.UTF_8)));
        wireMock.verify(0, postRequestedFor(urlEqualTo(sendPath())));
    }

    @Test
    void sendMessage_debugDisabled_doesNotLogForsendelse() {
        wireMock.stubFor(post(sendPath())
            .willReturn(okJson("{\"id\":\"%s\"}".formatted(UUID.randomUUID()))));
        Logger logger = (Logger) LoggerFactory.getLogger(SvarUtRestClient.FORSENDELSE_LOGGER_NAME);
        Level originalLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.INFO);

        try {
            client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class));
        } finally {
            logger.setLevel(originalLevel);
            logger.detachAppender(appender);
        }

        assertThat(appender.list).isEmpty();
    }

    @Test
    void sendMessage_rejectedBySvarUt_interruptsQueueWithErrorMessage() {
        stubSendError(400, "Bad Request", "Mottaker 910076787 finnes ikke", "MOTTAKER_FINNES_IKKE", "{\"mottaker\": \"910076787\"}");

        // QueueInterruptException gjør at meldingen får status FEIL med en gang i stedet for å bli forsøkt på nytt
        assertThatExceptionOfType(QueueInterruptException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)))
            .withMessage("SvarUt rejected the forsendelse: Status 400: Mottaker 910076787 finnes ikke"
                + " (errorCode=MOTTAKER_FINNES_IKKE) (errorDetails={mottaker=910076787})"
                + " (errorId=6f1c2d3e-4a5b-6c7d-8e9f-0a1b2c3d4e5f)");
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 413, 415, 422})
    void sendMessage_forsendelseRejectedBySvarUt_interruptsQueue(int status) {
        stubSendError(status, "Rejected",
            "mottaker.adresse.adresselinje1: size must be between 1 and 70, mottaker.adresse.postnummer: size must be between 1 and 20",
            null, "{}");

        assertThatExceptionOfType(QueueInterruptException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)))
            .withMessageStartingWith("SvarUt rejected the forsendelse: Status %d: mottaker.adresse.adresselinje1: size must be between 1 and 70".formatted(status))
            .withMessageNotContaining("errorDetails");
    }

    /**
     * Feil i konfigurasjon/tilgang, duplikater, rate limiting og serverfeil avbryter ikke køen, slik at meldingen
     * forsøkes sendt på nytt.
     */
    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404, 405, 408, 409, 429, 500, 503})
    void sendMessage_otherErrorFromSvarUt_doesNotInterruptQueue(int status) {
        stubSendError(status, "Error", "Prøv igjen senere", null, "{}");

        assertThatExceptionOfType(SvarUtKlientException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)))
            .withMessage("Status %d: Prøv igjen senere".formatted(status))
            .satisfies(e -> assertThat(e.getErrorMessage().getErrorId()).isEqualTo(UUID.fromString("6f1c2d3e-4a5b-6c7d-8e9f-0a1b2c3d4e5f")));
    }

    @Test
    void sendMessage_errorWithoutStatusInBody_doesNotInterruptQueue() {
        wireMock.stubFor(post(sendPath())
            .willReturn(aResponse()
                .withStatus(400)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"message\": \"Ukjent feil\"}")));

        assertThatExceptionOfType(RuntimeException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)))
            .isNotInstanceOf(QueueInterruptException.class);
    }

    @Test
    void sendMessage_nonJsonErrorResponse_throwsExceptionWithResponseBody() {
        wireMock.stubFor(post(sendPath())
            .willReturn(aResponse()
                .withStatus(502)
                .withHeader("Content-Type", "text/html")
                .withBody("<html><body>502 Bad Gateway</body></html>")));

        assertThatExceptionOfType(RuntimeException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(), mock(X509Certificate.class), mock(Reject.class)))
            .withMessageContaining("502 Bad Gateway")
            .isNotInstanceOf(QueueInterruptException.class);
    }

    private static void stubSendError(int status, String error, String message, String errorCode, String errorDetails) {
        wireMock.stubFor(post(sendPath())
            .willReturn(aResponse()
                .withStatus(status)
                .withHeader("Content-Type", "application/json")
                // Jetty krever WWW-Authenticate ved 401
                .withHeader("WWW-Authenticate", "Bearer")
                .withBody("""
                    {
                      "timestamp": 1761638400000,
                      "status": %d,
                      "error": "%s",
                      "errorId": "6f1c2d3e-4a5b-6c7d-8e9f-0a1b2c3d4e5f",
                      "path": "/api/v3/kontoer/%s/forsendelser/organisasjon",
                      "originalPath": "/api/v3/kontoer/%s/forsendelser/organisasjon",
                      "message": "%s",
                      "errorCode": %s,
                      "errorDetails": %s
                    }
                    """.formatted(status, error, KONTO_ID, KONTO_ID, message,
                    errorCode == null ? "null" : "\"" + errorCode + "\"", errorDetails))));
    }

    @Test
    void getForsendelseStatuser_mapsLestAndIgnoresOtherStatuses() {
        UUID lest = UUID.randomUUID();
        UUID mottatt = UUID.randomUUID();
        UUID avvist = UUID.randomUUID();
        wireMock.stubFor(post("/api/v3/kontoer/%s/forsendelser/status/sok".formatted(KONTO_ID))
            .willReturn(okJson("""
                {"statuser": [
                  {"id": "%s", "sisteStatusEndring": "2026-10-28T09:00:00+01:00", "status": "LEST"},
                  {"id": "%s", "sisteStatusEndring": "2026-10-28T09:00:00+01:00", "status": "MOTTATT"},
                  {"id": "%s", "sisteStatusEndring": "2026-10-28T09:00:00+01:00", "status": "AVVIST"}
                ]}
                """.formatted(lest, mottatt, avvist))));

        List<ForsendelseStatus> statuser = client.getForsendelseStatuser(SENDER, Set.of(lest.toString()));

        assertThat(statuser).hasSize(3);
        assertThat(statuser.getFirst().id()).isEqualTo(lest.toString());
        assertThat(statuser.getFirst().status().getStatus()).isEqualTo(ReceiptStatus.LEST.name());
        assertThat(statuser.get(1).status()).isNull();
        assertThat(statuser.get(2).status()).isNull();
        wireMock.verify(postRequestedFor(urlEqualTo("/api/v3/kontoer/%s/forsendelser/status/sok".formatted(KONTO_ID)))
            .withHeader("Authorization", equalTo("Bearer maskinporten-token"))
            .withRequestBody(equalToJson("{\"id\": [\"%s\"]}".formatted(lest))));
    }

    @Test
    void getForsendelseId_looksUpByEksternRef() {
        String forsendelseId = UUID.randomUUID().toString();
        wireMock.stubFor(get(urlPathEqualTo("/api/v2/kontoer/%s/forsendelser".formatted(KONTO_ID)))
            .willReturn(okJson("{\"forsendelseIds\": [\"%s\"]}".formatted(forsendelseId))));
        Conversation conversation = new Conversation()
            .setMessageId(MESSAGE_ID)
            .setSenderIdentifier(SENDER);

        assertThat(client.getForsendelseId(conversation)).isEqualTo(forsendelseId);
        wireMock.verify(getRequestedFor(urlEqualTo("/api/v2/kontoer/%s/forsendelser?eksternRef=%s".formatted(KONTO_ID, MESSAGE_ID))));
    }

    @Test
    void retreiveForsendelseTyper() {
        wireMock.stubFor(get("/api/v2/forsendelsestyper")
            .willReturn(okJson("{\"forsendelsestyper\": [\"Byggesak\", \"Plansak\"]}")));

        assertThat(client.retreiveForsendelseTyper(SENDER)).containsExactlyInAnyOrder("Byggesak", "Plansak");
        wireMock.verify(getRequestedFor(urlEqualTo("/api/v2/forsendelsestyper"))
            .withHeader("Authorization", equalTo("Bearer maskinporten-token"))
            .withHeader("IntegrasjonId", equalTo("integrasjon-id")));
    }

    @Test
    void sendMessage_onBehalfOf_usesTheirKontoIntegrationAndDelegatedToken() {
        UUID forsendelseId = UUID.randomUUID();
        wireMock.stubFor(post(sendPath(ON_BEHALF_OF_KONTO_ID))
            .willReturn(okJson("{\"id\":\"%s\"}".formatted(forsendelseId))));

        String result = client.sendMessage(MESSAGE_ID, message(ON_BEHALF_OF), mock(X509Certificate.class), mock(Reject.class));

        assertThat(result).isEqualTo(forsendelseId.toString());
        wireMock.verify(1, postRequestedFor(urlEqualTo(sendPath(ON_BEHALF_OF_KONTO_ID)))
            .withHeader("Authorization", equalTo("Bearer delegert-maskinporten-token"))
            .withHeader("IntegrasjonId", equalTo("annen-integrasjon-id"))
            .withHeader("IntegrasjonPassord", equalTo("annet-integrasjon-passord")));
    }

    @Test
    void sendMessage_senderWithoutPaaVegneAv_interruptsQueueWithoutCallingSvarUt() {
        // Et nytt forsøk feiler på samme måte til konfigurasjonen er rettet, så meldingen skal få status FEIL med en gang
        assertThatExceptionOfType(QueueInterruptException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message("974760673"), mock(X509Certificate.class), mock(Reject.class)))
            .withMessage("No SvarUt account for sender 974760673: add it under difi.move.fiks.ut.rest.paa-vegne-av");
        assertThat(wireMock.getAllServeEvents()).isEmpty();
    }

    @Test
    void getForsendelseStatuser_senderWithoutPaaVegneAv_failsWithSvarUtServiceException() {
        // Statuspollingen (DpfStatusStrategy) hopper over avsendere uten oppsett når den får SvarUtServiceException
        assertThatExceptionOfType(SvarUtServiceException.class)
            .isThrownBy(() -> client.getForsendelseStatuser("974760673", Set.of(UUID.randomUUID().toString())))
            .withMessageContaining("difi.move.fiks.ut.rest.paa-vegne-av");
        assertThat(wireMock.getAllServeEvents()).isEmpty();
    }

    @Test
    void getForsendelseStatuser_onBehalfOf_usesTheirKontoAndDelegatedToken() {
        UUID lest = UUID.randomUUID();
        String path = "/api/v3/kontoer/%s/forsendelser/status/sok".formatted(ON_BEHALF_OF_KONTO_ID);
        wireMock.stubFor(post(path)
            .willReturn(okJson("""
                {"statuser": [{"id": "%s", "sisteStatusEndring": "2026-10-28T09:00:00+01:00", "status": "LEST"}]}
                """.formatted(lest))));

        assertThat(client.getForsendelseStatuser(ON_BEHALF_OF, Set.of(lest.toString()))).hasSize(1);
        wireMock.verify(postRequestedFor(urlEqualTo(path))
            .withHeader("Authorization", equalTo("Bearer delegert-maskinporten-token"))
            .withHeader("IntegrasjonId", equalTo("annen-integrasjon-id")));
    }

    @Test
    void getForsendelseId_onBehalfOf_usesTheirKontoAndDelegatedToken() {
        String forsendelseId = UUID.randomUUID().toString();
        wireMock.stubFor(get(urlPathEqualTo("/api/v2/kontoer/%s/forsendelser".formatted(ON_BEHALF_OF_KONTO_ID)))
            .willReturn(okJson("{\"forsendelseIds\": [\"%s\"]}".formatted(forsendelseId))));
        Conversation conversation = new Conversation()
            .setMessageId(MESSAGE_ID)
            .setSenderIdentifier(ON_BEHALF_OF);

        assertThat(client.getForsendelseId(conversation)).isEqualTo(forsendelseId);
        wireMock.verify(getRequestedFor(urlEqualTo("/api/v2/kontoer/%s/forsendelser?eksternRef=%s".formatted(ON_BEHALF_OF_KONTO_ID, MESSAGE_ID)))
            .withHeader("Authorization", equalTo("Bearer delegert-maskinporten-token")));
    }

    @Test
    void retreiveForsendelseTyper_onBehalfOf_usesDelegatedToken() {
        wireMock.stubFor(get("/api/v2/forsendelsestyper")
            .willReturn(okJson("{\"forsendelsestyper\": [\"Byggesak\"]}")));

        assertThat(client.retreiveForsendelseTyper(ON_BEHALF_OF)).containsExactly("Byggesak");
        wireMock.verify(getRequestedFor(urlEqualTo("/api/v2/forsendelsestyper"))
            .withHeader("Authorization", equalTo("Bearer delegert-maskinporten-token"))
            .withHeader("IntegrasjonId", equalTo("annen-integrasjon-id")));
    }

    @Test
    void ownOrganizationAfterOnBehalfOf_usesOwnIdentityAgain() {
        wireMock.stubFor(get("/api/v2/forsendelsestyper")
            .willReturn(okJson("{\"forsendelsestyper\": [\"Byggesak\"]}")));

        client.retreiveForsendelseTyper(ON_BEHALF_OF);
        client.retreiveForsendelseTyper(SENDER);

        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/v2/forsendelsestyper"))
            .withHeader("Authorization", equalTo("Bearer delegert-maskinporten-token")));
        wireMock.verify(1, getRequestedFor(urlEqualTo("/api/v2/forsendelsestyper"))
            .withHeader("Authorization", equalTo("Bearer maskinporten-token"))
            .withHeader("IntegrasjonId", equalTo("integrasjon-id")));
    }

    @Test
    void sendMessage_tokenForOnBehalfOfFails_failsWithThatErrorWithoutCallingSvarUt() {
        // F.eks. fordi organisasjonen ikke har delegert ks:fiks i Altinn
        given(getSvarUtMaskinportenToken.createMaskinportenToken(ON_BEHALF_OF))
            .willThrow(new IllegalStateException("consumer_org not delegated"));

        assertThatExceptionOfType(IllegalStateException.class)
            .isThrownBy(() -> client.sendMessage(MESSAGE_ID, message(ON_BEHALF_OF), mock(X509Certificate.class), mock(Reject.class)))
            .withMessage("consumer_org not delegated");
        assertThat(wireMock.getAllServeEvents()).isEmpty();
    }

    private static String sendPath() {
        return sendPath(KONTO_ID);
    }

    private static String sendPath(UUID kontoId) {
        return "/api/v3/kontoer/%s/forsendelser/organisasjon".formatted(kontoId);
    }

    private static Resource resource(String content) {
        return new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Som CreateCMSDocument.encrypt, uten å kryptere: innholdet skrives til en pipe i en annen tråd, og kan bare leses
     * én gang.
     */
    private static Resource encrypted(Resource resource, Reject reject) {
        return new PipeResource(PLUMBER.pipe("Encrypting", inlet -> {
            try (InputStream inputStream = resource.getInputStream()) {
                inputStream.transferTo(inlet);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, reject), "Encrypted " + resource.getDescription());
    }

    private static NextMoveOutMessage message() {
        return message(SENDER);
    }

    private static NextMoveOutMessage message(String sender) {
        ArkivmeldingMessage arkivmeldingMessage = new ArkivmeldingMessage();
        arkivmeldingMessage.setSikkerhetsnivaa(4);
        arkivmeldingMessage.setDpf(new DpfSettings().setForsendelseType("Byggesak"));
        StandardBusinessDocument sbd = new StandardBusinessDocument();
        sbd.setAny(arkivmeldingMessage);

        NextMoveOutMessage message = new NextMoveOutMessage(MESSAGE_ID, MESSAGE_ID, "process", RECEIVER, sender, ServiceIdentifier.DPF, sbd);
        message.setFiles(Set.of(
            file("arkivmelding.xml", "application/xml"),
            file("hoveddokument.pdf", "application/pdf"),
            file("vedlegg.txt", "text/plain")));
        return message;
    }

    private static BusinessMessageFile file(String filename, String mimetype) {
        return new BusinessMessageFile()
            .setIdentifier(filename)
            .setFilename(filename)
            .setMimetype(mimetype);
    }
}
