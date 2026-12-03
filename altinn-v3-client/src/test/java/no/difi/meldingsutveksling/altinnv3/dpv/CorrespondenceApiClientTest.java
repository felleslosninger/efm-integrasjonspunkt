package no.difi.meldingsutveksling.altinnv3.dpv;

import no.difi.meldingsutveksling.altinnv3.token.TokenProducer;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CorrespondenceApiClientTest {

    private final CorrespondenceApiClient client = new CorrespondenceApiClient(
        mock(TokenProducer.class), new DotNotationFlattener(), mock(IntegrasjonspunktProperties.class));

    @Test
    void errorResponse_carriesStatusAndErrorCode() throws Exception {
        var response = mock(ClientHttpResponse.class);
        when(response.getStatusCode()).thenReturn(HttpStatus.BAD_REQUEST);
        when(response.getBody()).thenReturn(new ByteArrayInputStream(bytes("{\"status\":400,\"errorCode\":1036}")));

        var exception = assertThrows(CorrespondenceApiException.class,
            () -> client.getCorrespondenceApiException(request(), response));

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
        assertEquals(1036, exception.getErrorCode());
    }

    /**
     * Without the body it is unknown whether the error is permanent, e.g. a 400 with a configuration error code. The
     * exception has no status code, so the message is retried.
     */
    @Test
    void errorResponse_withUnreadableBody_hasNoStatusCode() throws Exception {
        var response = mock(ClientHttpResponse.class);
        var readFailure = new IOException("Connection reset");
        when(response.getStatusCode()).thenReturn(HttpStatus.BAD_REQUEST);
        when(response.getBody()).thenThrow(readFailure);

        var exception = assertThrows(CorrespondenceApiException.class,
            () -> client.getCorrespondenceApiException(request(), response));

        assertNull(exception.getStatusCode());
        assertNull(exception.getErrorCode());
        assertSame(readFailure, exception.getCause());
        assertTrue(exception.getMessage().contains("Connection reset"), exception.getMessage());
    }

    @Test
    void parseErrorCode_readsNumericErrorCode() {
        assertEquals(1036, client.parseErrorCode(bytes("""
            {"type":"https://tools.ietf.org/html/rfc9110#section-15.5.1","title":"Bad Request","status":400,
             "detail":"ResourceId must match an existing resource in the resource registry","errorCode":1036}""")));
    }

    @Test
    void parseErrorCode_readsPrefixedErrorCode() {
        assertEquals(1036, client.parseErrorCode(bytes("{\"status\":400,\"errorCode\":\"CORR-01036\"}")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "Invalid request",
        "{\"title\":\"Bad Request\",\"status\":400}",
        "{\"status\":400,\"errorCode\":null}",
        "{\"status\":400,\"errorCode\":\"CORR\"}",
        "[1036]"
    })
    void parseErrorCode_returnsNullWithoutErrorCode(String body) {
        assertNull(client.parseErrorCode(bytes(body)));
    }

    private static HttpRequest request() {
        var request = mock(HttpRequest.class);
        when(request.getURI()).thenReturn(URI.create("https://altinn.example/correspondence/api/v1/correspondence/upload"));
        return request;
    }

    private static byte[] bytes(String body) {
        return body.getBytes(StandardCharsets.UTF_8);
    }
}
