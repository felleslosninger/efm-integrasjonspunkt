package no.difi.meldingsutveksling.altinnv3.dpo;

import org.springframework.http.HttpStatusCode;

import java.util.Optional;

public class BrokerApiException extends RuntimeException {

    private final transient HttpStatusCode statusCode;

    public BrokerApiException() {
        super();
        this.statusCode = null;
    }

    public BrokerApiException(String message) {
        super(message);
        this.statusCode = null;
    }

    public BrokerApiException(String message, Throwable cause) {
        super(message, cause);
        this.statusCode = null;
    }

    /**
     * For an error response from the Altinn broker API.
     */
    public BrokerApiException(String message, HttpStatusCode statusCode) {
        super(message);
        this.statusCode = statusCode;
    }

    /**
     * @return the status of the error response from the Altinn broker API, or empty if the error is not an error response
     */
    public Optional<HttpStatusCode> getStatusCode() {
        return Optional.ofNullable(statusCode);
    }

}
