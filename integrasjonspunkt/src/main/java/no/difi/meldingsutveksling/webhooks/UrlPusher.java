package no.difi.meldingsutveksling.webhooks;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.scheduling.annotation.Async;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.URI;

@Slf4j
@RequiredArgsConstructor
public class UrlPusher {

    private final RestTemplate restTemplate;

    @Async("threadPoolTaskScheduler")
    public void pushAsync(String uri, String jsonPayload) {
        push(uri, jsonPayload);
    }

    void push(String uri, String jsonPayload) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        log.debug("Pushing to {}", uri);
        try {
            // Expand to a URI here (as exchange(String, ...) would) so the http.client.requests metrics are tagged
            // uri=none, not one uri tag per webhook endpoint
            URI pushUri = restTemplate.getUriTemplateHandler().expand(uri);
            ResponseEntity<String> responseEntity = restTemplate.exchange(pushUri, HttpMethod.POST, new HttpEntity<>(jsonPayload, headers), String.class);
            log.debug("Response was {} {}", responseEntity.getStatusCode().value(), HttpStatus.valueOf(responseEntity.getStatusCode().value()).getReasonPhrase());
        } catch (ResourceAccessException e) {
            log.warn("Webhook push failed for %s:".formatted(uri), e);
        }
    }

}
