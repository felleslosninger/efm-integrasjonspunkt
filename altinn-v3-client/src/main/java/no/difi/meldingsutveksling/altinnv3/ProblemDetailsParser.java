package no.difi.meldingsutveksling.altinnv3;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpResponse;

import java.nio.charset.StandardCharsets;

public class ProblemDetailsParser {

    // parses the Altinn v3 Problem Details response, also see RFC7807
    // https://datatracker.ietf.org/doc/html/rfc7807

    public static String parseClientHttpResponse(String prefix, ClientHttpResponse response) {
        try {
            return parse(prefix, response.getStatusCode(), response.getBody().readAllBytes());
        } catch (Exception e) {
            return "Unable to parse as Altinn ProblemDetails: " + e.getMessage() + "(NoProblemDetails)";
        }
    }

    /**
     * Same as {@link #parseClientHttpResponse}, for a body that has already been read, so the caller can also use it.
     */
    public static String parse(String prefix, HttpStatusCode statusCode, byte[] body) {
        if (body.length == 0) return "%s: %d %s, %s".formatted(prefix, statusCode.value(), statusCode.toString(), "No body returned");
        return "%s: %s".formatted(
            prefix,
            new String(body, StandardCharsets.UTF_8)
        );
    }

}
