package no.difi.meldingsutveksling.cucumber;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.cucumber.java.After;
import io.cucumber.java.Before;
import io.cucumber.java.en.And;
import io.cucumber.java.en.Given;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import no.difi.meldingsutveksling.ks.svarinn.SvarInnClient;
import no.difi.meldingsutveksling.nextmove.servicebus.ServiceBusRestClient;
import no.difi.meldingsutveksling.nextmove.servicebus.ServiceBusRestTemplate;
import org.mockito.Mockito;
import org.springframework.boot.restclient.test.MockServerRestTemplateCustomizer;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.client.UnorderedRequestExpectationManager;
import org.springframework.test.web.client.response.DefaultResponseCreator;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriBuilder;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.mockito.Answers.RETURNS_DEEP_STUBS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.between;
import static org.springframework.test.web.client.ExpectedCount.manyTimes;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

@RequiredArgsConstructor
public class MockServerRestSteps {

    private final RestClient restClient;
    private final ServiceBusRestTemplate serviceBusRestTemplate;
    private final ServiceBusRestClient serviceBusRestClient;
    private final SvarInnClient svarInnClient;
    private final WireMockServer wireMockServer;

    // this is just a dummy RestTemplate, actual code uses RestClient which is mocked as MockitoBean + Mockito
    private RestTemplate dummyServiceRegistryRestTemplate = new RestTemplate();

    private final Map<URI, RestClient.RequestHeadersSpec<?>> serviceRegistryRequests = new HashMap<>();

    private MockServerRestTemplateCustomizer mockServerRestTemplateCustomizer;
    private DefaultResponseCreator responseCreator;
    private ResponseActions responseActions;

    @Before
    @SneakyThrows
    public void before() {
        mockServerRestTemplateCustomizer = new MockServerRestTemplateCustomizer(UnorderedRequestExpectationManager.class);
        mockServerRestTemplateCustomizer.setDetectRootUri(false);
        mockServerRestTemplateCustomizer.customize(dummyServiceRegistryRestTemplate);
        mockServerRestTemplateCustomizer.customize(serviceBusRestTemplate);
        mockServerRestTemplateCustomizer.customize(svarInnClient.getRestTemplate());
    }

    @After
    public void after() {
        mockServerRestTemplateCustomizer.getServers().values().forEach(MockRestServiceServer::reset);
        mockServerRestTemplateCustomizer = null;
        responseActions = null;
        Mockito.reset(restClient);
        serviceRegistryRequests.clear();
    }

    private MockRestServiceServer getServer(String url) {
        return mockServerRestTemplateCustomizer.getServer(getRestTemplate(url));
    }

    @SuppressWarnings("squid:S1172")
    private RestTemplate getRestTemplate(String url) {
        if (url.startsWith(serviceBusRestClient.getBase())) {
            return serviceBusRestTemplate;
        } else if (url.startsWith(svarInnClient.getRootUri())) {
            return svarInnClient.getRestTemplate();
        }
        // for other uses just return the "generic" dummy rest template
        return dummyServiceRegistryRestTemplate;
    }

    @Given("^a \"([^\"]*)\" request to \"([^\"]*)\" will respond with status \"(\\d+)\" and the following \"([^\"]*)\"$")
    public void aRequestToWillRespondWithStatusAndTheFollowing(String method, String url, int statusCode, String contentType, String body) {
        this.responseActions = getServer(url)
                .expect(manyTimes(), requestTo(url))
                .andExpect(method(HttpMethod.valueOf(method)));

        responseActions
                .andRespond(withStatus(HttpStatus.valueOf(statusCode))
                        .contentType(MediaType.parseMediaType(contentType))
                        .body(body));
    }

    @Given("^a \"([^\"]*)\" request to \"([^\"]*)\" will respond with status \"(\\d+)\"$")
    public void aRequestToWillRespondWithStatus(String method, String url, int statusCode) {
        this.responseActions = getServer(url)
                .expect(manyTimes(), requestTo(url))
                .andExpect(method(HttpMethod.valueOf(method)));

        this.responseCreator = withStatus(HttpStatus.valueOf(statusCode));
        responseActions.andRespond(responseCreator);
    }

    /**
     * Expects exactly one request, and gives its body to the consumer so a later step can check it.
     */
    void expectOneRequest(String method, String url, int statusCode, Consumer<String> requestBody) {
        getServer(url)
                .expect(once(), requestTo(url))
                .andExpect(method(HttpMethod.valueOf(method)))
                .andExpect(request -> requestBody.accept(((MockClientHttpRequest) request).getBodyAsString()))
                .andRespond(withStatus(HttpStatus.valueOf(statusCode)));
    }

    /**
     * Responds to the first request with the first response, to the second with the second, and so on.
     */
    void respondInTurn(String method, String url, ResponseCreator... responses) {
        for (ResponseCreator response : responses) {
            getServer(url)
                    .expect(once(), requestTo(url))
                    .andExpect(method(HttpMethod.valueOf(method)))
                    .andRespond(response);
        }
    }

    /**
     * Expects any number of requests, also none, and counts them so a later step can check how many there were.
     */
    void countRequests(String method, String url, int statusCode, AtomicInteger count) {
        getServer(url)
                .expect(between(0, Integer.MAX_VALUE), requestTo(url))
                .andExpect(method(HttpMethod.valueOf(method)))
                .andExpect(request -> count.incrementAndGet())
                .andRespond(withStatus(HttpStatus.valueOf(statusCode)));
    }

    /**
     * Fails if an expected request to the server for the url was not made, or if the server got a request it did not expect.
     */
    void verifyRequests(String url) {
        getServer(url).verify();
    }

    @And("^the header \"([^\"]*)\"=\"([^\"]*)\"$")
    public void andTheHeader(String name, String value) {
        HttpHeaders httpHeaders = new HttpHeaders();
        httpHeaders.add(name, value);

        responseActions
                .andRespond(responseCreator
                        .headers(httpHeaders));
    }

    @And("^the following \"([^\"]*)\"$")
    public void andTheFollowing(String contentType, String body) {
        responseActions
                .andRespond(responseCreator
                        .contentType(MediaType.parseMediaType(contentType))
                        .body(body));
    }

    void andTheFollowing(String contentType, byte[] body) {
        responseActions
                .andRespond(responseCreator
                        .contentType(MediaType.parseMediaType(contentType))
                        .body(body));
    }

    @And("^a RestTemplate \"([^\"]*)\" request to \"([^\"]*)\" will respond with status \"([^\"]*)\" and the following \"([^\"]*)\" in \"([^\"]*)\"$")
    public void aRestTemplateRequestToWillRespondWithStatusAndTheFollowingIn(String method, String url, int statusCode, String contentType, String path) {
        this.responseActions = getServer(url)
                .expect(manyTimes(), requestTo(url))
                .andExpect(method(HttpMethod.valueOf(method)));

        responseActions
                .andRespond(withStatus(HttpStatus.valueOf(statusCode))
                        .contentType(MediaType.parseMediaType(contentType))
                        .body(new ClassPathResource(path)));
    }

    @And("^a \"([^\"]*)\" request to \"([^\"]*)\" will respond with status \"([^\"]*)\" and the following \"([^\"]*)\" in \"([^\"]*)\"$")
    public void aRestClientRequestToWillRespondWithStatusAndTheFollowingIn(String method, String url, int statusCode, String contentType, String path) throws IOException {
        var response = new String(new ClassPathResource(path).getInputStream().readAllBytes());
        when(serviceRegistryRequest(url).retrieve().toEntity(String.class).getBody()).thenReturn(response);
    }

    /**
     * ServiceRegistryRestClient calls restClient.get().uri(String template, Function uriFunction), where the function
     * expands the template. The function is applied here as RestClient does, and the request stubbed for the resulting
     * URL is returned, so the steps can stub concrete URLs. A URL that is not stubbed gets an empty deep stub, as before.
     */
    private RestClient.RequestHeadersSpec<?> serviceRegistryRequest(String url) {
        if (serviceRegistryRequests.isEmpty()) {
            RestClient.RequestHeadersSpec<?> notStubbed = mock(RestClient.RequestHeadersSpec.class, RETURNS_DEEP_STUBS);
            when(restClient.get().uri(anyString(), any(Function.class))).thenAnswer(invocation -> {
                String uriTemplate = invocation.getArgument(0);
                Function<UriBuilder, URI> uriFunction = invocation.getArgument(1);
                URI uri = uriFunction.apply(UriComponentsBuilder.fromUriString(uriTemplate));
                return serviceRegistryRequests.getOrDefault(uri, notStubbed);
            });
        }
        return serviceRegistryRequests.computeIfAbsent(URI.create(url), u -> mock(RestClient.RequestHeadersSpec.class, RETURNS_DEEP_STUBS));
    }

    @And("^a \"([^\"]*)\" request to \"([^\"]*)\" will fail with status \"(\\d+)\"$")
    public void aRestClientRequestToWillFailWithStatus(String method, String url, int statusCode) {
        HttpStatus status = HttpStatus.valueOf(statusCode);
        byte[] body = """
            {"error":"%s","error_description":"%s"}""".formatted(status.name(), status.getReasonPhrase()).getBytes(StandardCharsets.UTF_8);
        RuntimeException exception = status.is5xxServerError()
            ? HttpServerErrorException.create(status, status.getReasonPhrase(), HttpHeaders.EMPTY, body, StandardCharsets.UTF_8)
            : HttpClientErrorException.create(status, status.getReasonPhrase(), HttpHeaders.EMPTY, body, StandardCharsets.UTF_8);
        when(serviceRegistryRequest(url).retrieve().toEntity(String.class)).thenThrow(exception);
    }

    @And("^a CorrespondenceClient request to \"([^\"]*)\" will respond with the following payload:$")
    public void aCorrespondenceClientRequestToWillRespondWithStatusAndTheFollowingIn(String url, String response) {
        wireMockServer.stubFor(post(urlEqualTo(url))
            .willReturn(aResponse()
                .withStatus(200)
                .withBody(response)
                .withHeader("Content-Type", "application/json")));
    }

}
