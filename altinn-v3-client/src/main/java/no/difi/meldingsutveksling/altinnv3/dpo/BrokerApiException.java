package no.difi.meldingsutveksling.altinnv3.dpo;

import lombok.Getter;
import org.springframework.http.HttpStatusCode;

@Getter
public class BrokerApiException extends RuntimeException {

    /**
     * The status of Altinn's error response, or null if the error is not an error response.
     */
    private final HttpStatusCode statusCode;

    public BrokerApiException() {
        super();
        this.statusCode = null;
    }

    public BrokerApiException(String message) {
        super(message);
        this.statusCode = null;
    }

    public BrokerApiException(String message, HttpStatusCode statusCode) {
        super(message);
        this.statusCode = statusCode;
    }

    public BrokerApiException(String message, Throwable cause) {
        super(message, cause);
        this.statusCode = null;
    }

}
