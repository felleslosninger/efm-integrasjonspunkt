package no.difi.meldingsutveksling.observability;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriTemplate;

import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.ExpectedCount.manyTimes;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MetricsRestClientInterceptorTest {

    private SimpleMeterRegistry meterRegistry;
    private RestClient restClient;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        // Built like the RestClient in Oauth2RestTemplateConfig
        RestClient.Builder builder = RestClient.builder(new RestTemplate())
            .requestInterceptor(new MetricsRestClientInterceptor(meterRegistry));
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(manyTimes(), anything()).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        restClient = builder.build();
    }

    @Test
    void uriTagIsTemplateSoEachIdentifierDoesNotGetItsOwnTag() {
        String template = "https://sr.example.no/serviceregistry/identifier/{identifier}/process/{process}?securityLevel={securityLevel}";
        for (String identifier : new String[]{"910075918", "991825827", "09118532322"}) {
            restClient.get()
                .uri(template, Map.of("identifier", identifier, "process", "urn:no:difi:profile:arkivmelding:administrasjon:ver1.0", "securityLevel", "3"))
                .retrieve()
                .toBodilessEntity();
        }

        assertThat(uriTags()).containsExactly("/serviceregistry/identifier/{identifier}/process/{process}");
        assertThat(meterRegistry.get("http.client.requests.total").counter().count()).isEqualTo(3);
        assertThat(meterRegistry.get("http.client.requests.total").counter().getId().getTag("clientName")).isEqualTo("sr.example.no");
    }

    @Test
    void uriTagIsTemplateWhenUriFunctionExpandsIt() {
        // As in ServiceRegistryRestClient
        String template = "https://sr.example.no/serviceregistry/virksert/{identifier}";
        for (String identifier : new String[]{"910075918", "991825827"}) {
            restClient.get()
                .uri(template, uriBuilder -> new UriTemplate(template).expand(identifier))
                .retrieve()
                .toBodilessEntity();
        }

        assertThat(uriTags()).containsExactly("/serviceregistry/virksert/{identifier}");
    }

    @Test
    void uriTagIsNoneWithoutTemplate() {
        restClient.get().uri(URI.create("https://sr.example.no/identifier/910075918")).retrieve().toBodilessEntity();
        restClient.get().uri(URI.create("https://sr.example.no/identifier/991825827")).retrieve().toBodilessEntity();

        assertThat(uriTags()).containsExactly("none");
    }

    @Test
    void uriTagIsSlashForTemplateWithoutPath() {
        restClient.get().uri("https://sr.example.no?q={q}", "x").retrieve().toBodilessEntity();

        assertThat(uriTags()).containsExactly("/");
    }

    private List<String> uriTags() {
        return meterRegistry.getMeters().stream()
            .filter(m -> m.getId().getName().equals("http.client.requests.total"))
            .map(Meter::getId)
            .map(id -> id.getTag("uri"))
            .distinct()
            .toList();
    }
}
