package no.difi.meldingsutveksling.exceptions;

import no.difi.meldingsutveksling.altinnv3.dpo.BrokerApiException;
import no.difi.meldingsutveksling.dpi.client.Blame;
import no.difi.meldingsutveksling.dpi.client.DpiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatusCode;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which errors are transient is also covered by JmsListenerErrorHandlerTest.
 */
class TransientErrorsTest {

    @Test
    void responseBodyOverSeveralLinesIsDescribedOnOneLine() {
        DpiException serverError = new DpiException(
                "503 Service Unavailable from POST https://corner2.example/api/v2/dpi/messages/out:%n{%n  \"error\":\t\"Unavailable\"%n}%n".formatted(),
                Blame.SERVER);

        assertThat(TransientErrors.describe(new IllegalStateException(serverError)))
                .contains("no.difi.meldingsutveksling.dpi.client.DpiException: "
                        + "503 Service Unavailable from POST https://corner2.example/api/v2/dpi/messages/out: { \"error\": \"Unavailable\" }");
    }

    @Test
    void longDescriptionIsCut() {
        DpiException serverError = new DpiException("500 Internal Server Error:%n%s".formatted("x".repeat(10_000)), Blame.SERVER);

        String description = TransientErrors.describe(serverError).orElseThrow();

        assertThat(description)
                .hasSize(TransientErrors.MAX_DESCRIPTION_LENGTH + 1)
                .startsWith("no.difi.meldingsutveksling.dpi.client.DpiException: 500 Internal Server Error: xxx")
                .endsWith("x…");
    }

    @Test
    void brokerApiErrorResponseIsTransientFor5xx() {
        assertThat(TransientErrors.describe(new BrokerApiException("Broker api error", HttpStatusCode.valueOf(502))))
                .contains("no.difi.meldingsutveksling.altinnv3.dpo.BrokerApiException: Broker api error");
        assertThat(TransientErrors.describe(new BrokerApiException("Broker api error", HttpStatusCode.valueOf(403))))
                .isEmpty();
    }

    @Test
    void brokerApiExceptionWithoutStatusIsNotTransientInItself() {
        assertThat(TransientErrors.describe(new BrokerApiException("Result from initialize call to Altinn was null.")))
                .isEmpty();
        assertThat(TransientErrors.describe(new BrokerApiException("Failed when trying to send DPO message",
                new IOException("No such file"))))
                .isEmpty();
    }
}
