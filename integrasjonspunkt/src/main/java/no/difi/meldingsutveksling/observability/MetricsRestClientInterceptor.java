package no.difi.meldingsutveksling.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import org.jetbrains.annotations.NotNull;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@Component
public class MetricsRestClientInterceptor implements ClientHttpRequestInterceptor {

    // Request attribute RestClient sets to the URI template when calling uri(String template, ...),
    // see DefaultRestClient.URI_TEMPLATE_ATTRIBUTE. MetricsRestClientInterceptorTest fails if Spring changes it.
    static final String URI_TEMPLATE_ATTRIBUTE = RestClient.class.getName() + ".uriTemplate";
    private static final Pattern BEFORE_PATH = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*://[^/?]*");

    private final MeterRegistry meterRegistry;

    public MetricsRestClientInterceptor(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @NotNull
    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {

        long startTime = System.nanoTime();
        String method = request.getMethod().name();

        URI uri = request.getURI();
        String clientName = uri.getHost();
        String sanitizedUri = getUriTag(request);

        try {

            ClientHttpResponse response = execution.execute(request, body);

            long duration = System.nanoTime() - startTime;
            String status = String.valueOf(response.getStatusCode().value());
            String outcome = getOutcome(status);

            /*
            provide the same metrics tags as the DefaultRestTemplateExchangeTagsProvider
            method, uri, clientName, status (code), outcome (string), exception (classname, if any)
            */

            Tags commonTags = Tags.of(
                "method", method,
                "uri", sanitizedUri,
                "clientName", clientName,
                "status", status,
                "outcome", outcome,
                "exception", "None"
            );

            meterRegistry.counter("http.client.requests.total", commonTags).increment();
            meterRegistry.timer("http.client.requests.duration", commonTags).record(duration, TimeUnit.NANOSECONDS);

            // Custom metric: Count 4xx and 5xx errors separately
            if (status.startsWith("4") || status.startsWith("5")) {
                meterRegistry.counter("http.client.requests.errors", commonTags).increment();
            }

            return response;

        } catch (IOException ex) {

            long duration = System.nanoTime() - startTime;

            Tags errorTags = Tags.of(
                "method", method,
                "uri", sanitizedUri,
                "clientName", clientName,
                "status", "IO_ERROR",
                "outcome", "UNKNOWN",
                "exception", ex.getClass().getSimpleName()
            );

            meterRegistry.counter("http.client.requests.total", errorTags).increment();
            meterRegistry.timer("http.client.requests.duration", errorTags).record(duration, TimeUnit.NANOSECONDS);
            meterRegistry.counter("http.client.requests.errors", errorTags).increment();

            throw ex;
        }

    }

    /**
     * The uri tag is the path of the URI template (e.g. /identifier/{identifier}), like Spring's own
     * http.client.requests observation, but without the query part of the template. The expanded path would give
     * one tag value per identifier, and Spring Boot stops registering http.client.requests* meters after 100 uri
     * values ("Reached the maximum number of 'uri' tags for 'http.client.requests'").
     * Requests made without a URI template are tagged "none", as in Spring's observation.
     */
    static String getUriTag(HttpRequest request) {
        if (request.getAttributes().get(URI_TEMPLATE_ATTRIBUTE) instanceof String uriTemplate) {
            String path = BEFORE_PATH.matcher(uriTemplate).replaceFirst("");
            int queryStart = path.indexOf('?');
            if (queryStart >= 0) {
                path = path.substring(0, queryStart);
            }
            return path.startsWith("/") ? path : "/" + path;
        }
        return "none";
    }

    private String getOutcome(String status) {
        if (status.startsWith("2")) return "SUCCESS";
        if (status.startsWith("4")) return "CLIENT_ERROR";
        if (status.startsWith("5")) return "SERVER_ERROR";
        return "UNKNOWN";
    }

}
