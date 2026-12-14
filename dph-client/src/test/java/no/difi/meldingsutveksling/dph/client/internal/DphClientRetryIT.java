package no.difi.meldingsutveksling.dph.client.internal;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import no.difi.meldingsutveksling.domain.Iso6523;
import no.difi.meldingsutveksling.dph.client.DphException;
import no.difi.meldingsutveksling.nhn.adapter.model.IncomingMessage;
import no.ks.fiks.hdir.FeilmeldingForApplikasjonskvittering;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.netty.http.client.PrematureCloseException;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

@MockitoSettings(strictness = Strictness.LENIENT)
class DphClientRetryIT {

    @RegisterExtension
    static WireMockExtension wireMockExtension = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    private DphClientImpl dphClient;

    @Mock
    private DphParcelService parcelService;
    @Mock
    private CreateMaskinportenToken createMaskinportenToken;

    private final Iso6523 onBehalfOf = Iso6523.parse("0192:987654321");

    @BeforeEach
    void setUp() {
        parcelService = mock(DphParcelService.class);
        createMaskinportenToken = mock(CreateMaskinportenToken.class);

        WebClient webClient = WebClient.builder()
            .baseUrl(wireMockExtension.baseUrl())
            .build();
        dphClient = new DphClientImpl(
            webClient,
            new CreateMultipart(),
            parcelService,
            new DphClientErrorHandlerImpl(),
            createMaskinportenToken
        );

        given(createMaskinportenToken.createMaskinportenToken(onBehalfOf)).willReturn("dummy-token");
    }

    @Test
    void shouldNotRetryOn4xx() {
        String messageId = "test-id";
        wireMockExtension.stubFor(get(urlEqualTo("/messages/out/" + messageId + "/statuses"))
            .willReturn(aResponse()
                .withStatus(400)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"errorCode\": \"400\", \"message\": \"Bad Request\"}")));

        assertThatExceptionOfType(Exception.class)
            .isThrownBy(() -> dphClient.getStatus(onBehalfOf, messageId));

        wireMockExtension.verify(1, getRequestedFor(urlEqualTo("/messages/out/" + messageId + "/statuses")));
    }

    @Test
    void shouldKeepHttpResponseAsCauseOfDphException() {
        wireMockExtension.stubFor(get(urlEqualTo("/notifications/unread?herId=1111"))
            .willReturn(aResponse()
                .withStatus(403)
                .withHeader("Content-Type", "application/json")
                .withBody("""
                    {"status": 403, "reason": "Forbidden", "errorCode": "FORBIDDEN", "message": "No access to HER-id",
                     "path": "/notifications/unread", "requestId": "req-1", "timestamp": "2026-10-26T10:00:00Z"}""")));

        assertThatExceptionOfType(DphException.class)
            .isThrownBy(() -> dphClient.getUnreadNotifications(onBehalfOf, 1111, null))
            .satisfies(e -> {
                assertThat(e.getStatusCode()).isEqualTo(403);
                assertThat(e.getErrorCode()).isEqualTo("FORBIDDEN");
                assertThat(e.getCause()).isInstanceOfSatisfying(WebClientResponseException.class,
                    cause -> assertThat(cause.getResponseBodyAsString()).contains("No access to HER-id"));
            });
    }

    @Test
    void shouldThrowDphExceptionWhenErrorBodyIsNotApiError() {
        wireMockExtension.stubFor(get(urlEqualTo("/notifications/unread?herId=1111"))
            .willReturn(aResponse()
                .withStatus(403)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\": \"No access to HER-id\"}")));

        assertThatExceptionOfType(DphException.class)
            .isThrownBy(() -> dphClient.getUnreadNotifications(onBehalfOf, 1111, null))
            .satisfies(e -> {
                assertThat(e.getStatusCode()).isEqualTo(403);
                assertThat(e.getErrorCode()).isEqualTo(FeilmeldingForApplikasjonskvittering.ANNEN_FEIL.getVerdi());
                assertThat(e.getCause()).isInstanceOfSatisfying(WebClientResponseException.class,
                    cause -> assertThat(cause.getResponseBodyAsString()).contains("No access to HER-id"));
            });
    }

    @Test
    void shouldRetryOn5xx() {
        String messageId = "test-id";
        wireMockExtension.stubFor(get(urlEqualTo("/messages/out/" + messageId + "/statuses"))
            .willReturn(aResponse()
                .withStatus(500)));

        assertThatExceptionOfType(Exception.class)
            .isThrownBy(() -> dphClient.getStatus(onBehalfOf, messageId));

        // 1 original call + 3 retries = 4 total calls
        wireMockExtension.verify(4, getRequestedFor(urlEqualTo("/messages/out/" + messageId + "/statuses")));
    }

    @Test
    void getStatusRetriesOnceWhenConnectionClosedBeforeResponse() {
        String url = "/messages/out/test-id/statuses";
        // E.g. the NHN adapter closed a pooled keep-alive connection just as it was reused
        stubGetConnectionClosedOnceThen(url, aResponse()
            .withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("[]"));

        assertThat(dphClient.getStatus(onBehalfOf, "test-id")).isEmpty();

        wireMockExtension.verify(2, getRequestedFor(urlEqualTo(url)));
    }

    @Test
    void getStatusFailsWhenConnectionClosedBeforeResponseTwice() {
        String url = "/messages/out/test-id/statuses";
        wireMockExtension.stubFor(get(urlEqualTo(url))
            .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE)));

        assertThatExceptionOfType(WebClientRequestException.class)
            .isThrownBy(() -> dphClient.getStatus(onBehalfOf, "test-id"))
            .withCauseInstanceOf(PrematureCloseException.class);

        wireMockExtension.verify(2, getRequestedFor(urlEqualTo(url)));
    }

    @Test
    void getUnreadNotificationsRetriesOnceWhenConnectionClosedBeforeResponse() {
        String url = "/notifications/unread?herId=1111";
        stubGetConnectionClosedOnceThen(url, aResponse()
            .withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("[]"));

        assertThat(dphClient.getUnreadNotifications(onBehalfOf, 1111, null)).isEmpty();

        wireMockExtension.verify(2, getRequestedFor(urlEqualTo(url)));
    }

    @Test
    void getMessageRetriesOnceWhenConnectionClosedBeforeResponse() {
        String url = "/messages/in/m-1?receiverHerId=1111";
        stubGetConnectionClosedOnceThen(url, aResponse()
            .withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("""
                {"id": "m-1", "receiverHerId": 1111, "senderHerId": 2222, "businessDocumentId": "bd-1",
                 "businessDocumentDate": "2026-11-23T10:00:00+01:00", "isAppRec": false}"""));

        assertThat(dphClient.getMessage(onBehalfOf, 1111, "m-1")).isEqualTo(new IncomingMessage("m-1", 1111, 2222, "bd-1",
            OffsetDateTime.parse("2026-11-23T10:00:00+01:00"), false));

        wireMockExtension.verify(2, getRequestedFor(urlEqualTo(url)));
    }

    @Test
    void deleteNotificationsIsNotRetriedWhenConnectionClosedBeforeResponse() {
        wireMockExtension.stubFor(post(urlEqualTo("/notifications/delete"))
            .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE)));

        assertThatExceptionOfType(WebClientRequestException.class)
            .isThrownBy(() -> dphClient.deleteNotifications(onBehalfOf, List.of("n-1")))
            .withCauseInstanceOf(PrematureCloseException.class);

        wireMockExtension.verify(1, postRequestedFor(urlEqualTo("/notifications/delete")));
    }

    @Test
    void receiveBusinessDocumentIsNotRetriedWhenConnectionClosedBeforeResponse() {
        wireMockExtension.stubFor(post(urlEqualTo("/messages/in"))
            .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE)));

        assertThatExceptionOfType(WebClientRequestException.class)
            .isThrownBy(() -> dphClient.receiveBusinessDocument(onBehalfOf, "jwe-token"))
            .withCauseInstanceOf(PrematureCloseException.class);

        wireMockExtension.verify(1, postRequestedFor(urlEqualTo("/messages/in")));
    }

    @Test
    void markAsDownloadedIsNotRetriedWhenConnectionClosedBeforeResponse() {
        String url = "/messages/in/m-1/downloaded?receiverHerId=1111";
        wireMockExtension.stubFor(post(urlEqualTo(url))
            .willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE)));

        assertThatExceptionOfType(WebClientRequestException.class)
            .isThrownBy(() -> dphClient.markAsDownloaded(onBehalfOf, 1111, "m-1"))
            .withCauseInstanceOf(PrematureCloseException.class);

        wireMockExtension.verify(1, postRequestedFor(urlEqualTo(url)));
    }

    @Test
    void getStatusRetriesOnceWhenConnectionResetBeforeResponse() {
        String url = "/messages/out/test-id/statuses";
        // E.g. the NHN adapter, or a firewall or load balancer in front of it, reset a pooled keep-alive connection
        stubGetFaultOnceThen(url, Fault.CONNECTION_RESET_BY_PEER, aResponse()
            .withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("[]"));

        assertThat(dphClient.getStatus(onBehalfOf, "test-id")).isEmpty();

        wireMockExtension.verify(2, getRequestedFor(urlEqualTo(url)));
    }

    @Test
    void getUnreadNotificationsRetriesOnceWhenConnectionResetBeforeResponse() {
        String url = "/notifications/unread?herId=1111";
        stubGetFaultOnceThen(url, Fault.CONNECTION_RESET_BY_PEER, aResponse()
            .withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("[]"));

        assertThat(dphClient.getUnreadNotifications(onBehalfOf, 1111, null)).isEmpty();

        wireMockExtension.verify(2, getRequestedFor(urlEqualTo(url)));
    }

    @Test
    void getMessageRetriesOnceWhenConnectionResetBeforeResponse() {
        String url = "/messages/in/m-1?receiverHerId=1111";
        stubGetFaultOnceThen(url, Fault.CONNECTION_RESET_BY_PEER, aResponse()
            .withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody("""
                {"id": "m-1", "receiverHerId": 1111, "senderHerId": 2222, "businessDocumentId": "bd-1",
                 "businessDocumentDate": "2026-11-23T10:00:00+01:00", "isAppRec": false}"""));

        assertThat(dphClient.getMessage(onBehalfOf, 1111, "m-1")).isEqualTo(new IncomingMessage("m-1", 1111, 2222, "bd-1",
            OffsetDateTime.parse("2026-11-23T10:00:00+01:00"), false));

        wireMockExtension.verify(2, getRequestedFor(urlEqualTo(url)));
    }

    @Test
    void getMessageFailsWhenConnectionResetBeforeResponseTwice() {
        String url = "/messages/in/m-1?receiverHerId=1111";
        wireMockExtension.stubFor(get(urlEqualTo(url))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        assertThatIsConnectionReset(catchThrowable(() -> dphClient.getMessage(onBehalfOf, 1111, "m-1")));

        wireMockExtension.verify(2, getRequestedFor(urlEqualTo(url)));
    }

    @Test
    void deleteNotificationsIsNotRetriedWhenConnectionResetBeforeResponse() {
        wireMockExtension.stubFor(post(urlEqualTo("/notifications/delete"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        assertThatIsConnectionReset(catchThrowable(() -> dphClient.deleteNotifications(onBehalfOf, List.of("n-1"))));

        wireMockExtension.verify(1, postRequestedFor(urlEqualTo("/notifications/delete")));
    }

    @Test
    void receiveBusinessDocumentIsNotRetriedWhenConnectionResetBeforeResponse() {
        wireMockExtension.stubFor(post(urlEqualTo("/messages/in"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        assertThatIsConnectionReset(catchThrowable(() -> dphClient.receiveBusinessDocument(onBehalfOf, "jwe-token")));

        wireMockExtension.verify(1, postRequestedFor(urlEqualTo("/messages/in")));
    }

    @Test
    void markAsDownloadedIsNotRetriedWhenConnectionResetBeforeResponse() {
        String url = "/messages/in/m-1/downloaded?receiverHerId=1111";
        wireMockExtension.stubFor(post(urlEqualTo(url))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        assertThatIsConnectionReset(catchThrowable(() -> dphClient.markAsDownloaded(onBehalfOf, 1111, "m-1")));

        wireMockExtension.verify(1, postRequestedFor(urlEqualTo(url)));
    }

    // SocketException("Connection reset") with the JDK (NIO) transport, e.g. on Windows, and
    // Errors.NativeIoException("recvAddress(..) failed with error(-104): Connection reset by peer") with native epoll
    // on Linux
    private static void assertThatIsConnectionReset(Throwable e) {
        assertThat(e).isInstanceOf(WebClientRequestException.class);
        assertThat(e.getCause())
            .isInstanceOf(IOException.class)
            .hasMessageContaining("Connection reset");
    }

    private void stubGetConnectionClosedOnceThen(String url, ResponseDefinitionBuilder response) {
        stubGetFaultOnceThen(url, Fault.EMPTY_RESPONSE, response);
    }

    private void stubGetFaultOnceThen(String url, Fault fault, ResponseDefinitionBuilder response) {
        wireMockExtension.stubFor(get(urlEqualTo(url))
            .inScenario("fault once")
            .whenScenarioStateIs(Scenario.STARTED)
            .willReturn(aResponse().withFault(fault))
            .willSetStateTo("fault returned"));
        wireMockExtension.stubFor(get(urlEqualTo(url))
            .inScenario("fault once")
            .whenScenarioStateIs("fault returned")
            .willReturn(response));
    }
}
