package no.difi.meldingsutveksling.nextmove;

import net.logstash.logback.marker.LogstashMarker;
import net.logstash.logback.marker.Markers;
import no.difi.meldingsutveksling.dpi.MeldingsformidlerException;
import no.difi.meldingsutveksling.dpi.client.Blame;
import no.difi.meldingsutveksling.dpi.client.DpiException;
import no.difi.meldingsutveksling.logging.Audit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.slf4j.Marker;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.reactive.function.client.WebClientRequestException;

import java.io.IOException;
import java.net.URI;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mockStatic;
import static org.springframework.http.HttpStatus.BAD_REQUEST;

/**
 * Mocks {@link Audit} with a thread-local static mock, since log output can not be captured reliably while test
 * classes run concurrently.
 * <p>
 * The stack trace of a transient error is logged with {@code Audit.logger.debug(…)}, a call on the logger field that
 * the static mock does not intercept, so the debug line is not verified here.
 */
class SendFailureAuditTest {

    private final MockedStatic<Audit> audit = mockStatic(Audit.class);
    private final LogstashMarker marker = Markers.append("message_id", "1234");

    @AfterEach
    void closeAudit() {
        audit.close();
    }

    /**
     * The exception chain a DPI message gets when corner 2 closes the connection while the message is uploaded.
     */
    @Test
    void transientErrorIsLoggedAsWarningWithCauseOnOneLine() {
        IOException closed = new IOException("Connection has been closed BEFORE response, while sending request body");
        WebClientRequestException requestException = new WebClientRequestException(closed, HttpMethod.POST,
                URI.create("https://corner2.example/api/v2/dpi/messages/out"), HttpHeaders.EMPTY);
        MeldingsformidlerException failure = new MeldingsformidlerException("Send DPI message failed!",
                new DpiException("Sending failed!", requestException, Blame.CLIENT));

        SendFailureAudit.sendFailed("Failed to send message to DPI", marker, failure);

        audit.verify(() -> Audit.warn("Failed to send message to DPI: "
                + "org.springframework.web.reactive.function.client.WebClientRequestException: "
                + "Connection has been closed BEFORE response, while sending request body", marker));
        audit.verifyNoMoreInteractions();
    }

    @Test
    void otherErrorIsLoggedAsErrorWithStackTrace() {
        DpiException failure = new DpiException("400 Bad Request", Blame.CLIENT);

        SendFailureAudit.sendFailed("Failed to send message to DPI", marker, failure);

        audit.verify(() -> Audit.error("Failed to send message to DPI", (Marker) marker, failure));
        audit.verifyNoMoreInteractions();
    }

    @Test
    void clientErrorResponseIsLoggedAsError() {
        HttpClientErrorException failure = new HttpClientErrorException(BAD_REQUEST);

        SendFailureAudit.sendFailed("Error sending message", marker, new IllegalStateException(failure));

        audit.verify(() -> Audit.error(anyString(), same((Marker) marker), any(IllegalStateException.class)));
        audit.verifyNoMoreInteractions();
    }
}
