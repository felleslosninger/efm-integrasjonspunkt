package no.difi.meldingsutveksling.dpi.client.internal;

import no.difi.meldingsutveksling.dpi.client.Blame;
import no.difi.meldingsutveksling.dpi.client.DpiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;

class DpiClientErrorHandlerImplTest {

    private final DpiClientErrorHandlerImpl errorHandler = new DpiClientErrorHandlerImpl();

    @Test
    void serverErrorIsBlamedOnTheServerAndKeepsTheResponseAsCause() {
        StepVerifier.create(errorHandler.apply(response(HttpStatus.SERVICE_UNAVAILABLE, "Try again later")))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(DpiException.class, e -> {
                            assertThat(e.getBlame()).isEqualTo(Blame.SERVER);
                            assertThat(e.getMessage()).contains("503", "Try again later");
                            assertThat(e.getCause()).isInstanceOfSatisfying(WebClientResponseException.class,
                                    cause -> assertThat(cause.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
                        }))
                .verify();
    }

    /**
     * The status is what tells a transient client error (408, 429) from one that will fail the same way again.
     */
    @Test
    void clientErrorIsBlamedOnTheClientAndKeepsTheStatus() {
        StepVerifier.create(errorHandler.apply(response(HttpStatus.TOO_MANY_REQUESTS, "Slow down")))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(DpiException.class, e -> {
                            assertThat(e.getBlame()).isEqualTo(Blame.CLIENT);
                            assertThat(e.getCause()).isInstanceOfSatisfying(WebClientResponseException.class,
                                    cause -> assertThat(cause.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
                        }))
                .verify();
    }

    private static ClientResponse response(HttpStatus status, String body) {
        return ClientResponse.create(status).body(body).build();
    }
}
