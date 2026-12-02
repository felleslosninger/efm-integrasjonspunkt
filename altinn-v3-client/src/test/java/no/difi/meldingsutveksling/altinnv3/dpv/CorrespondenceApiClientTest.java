package no.difi.meldingsutveksling.altinnv3.dpv;

import no.difi.meldingsutveksling.altinnv3.token.TokenProducer;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

class CorrespondenceApiClientTest {

    private final CorrespondenceApiClient client = new CorrespondenceApiClient(
        mock(TokenProducer.class), new DotNotationFlattener(), mock(IntegrasjonspunktProperties.class));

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

    private static byte[] bytes(String body) {
        return body.getBytes(StandardCharsets.UTF_8);
    }
}
