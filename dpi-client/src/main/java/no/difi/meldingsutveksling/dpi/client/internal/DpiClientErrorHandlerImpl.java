package no.difi.meldingsutveksling.dpi.client.internal;

import no.difi.meldingsutveksling.dpi.client.Blame;
import no.difi.meldingsutveksling.dpi.client.DpiException;
import org.springframework.web.reactive.function.client.ClientResponse;
import reactor.core.publisher.Mono;

public class DpiClientErrorHandlerImpl implements DpiClientErrorHandler {
    /**
     * Keeps the {@link org.springframework.web.reactive.function.client.WebClientResponseException} as cause, so that
     * the HTTP status is available, e.g. to tell whether the error is transient (408, 429 and 5xx).
     */
    @Override
    public Mono<DpiException> apply(ClientResponse response) {
        return response.createException()
                .flatMap(ex -> Mono.error(new DpiException(
                "%s:%n%s".formatted(ex.getMessage(), ex.getResponseBodyAsString()),
                        ex,
                        getBlame(response))));
    }

    private Blame getBlame(ClientResponse response) {
        return response.statusCode().is5xxServerError() ? Blame.SERVER : Blame.CLIENT;
    }
}
