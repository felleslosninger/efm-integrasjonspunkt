package no.difi.meldingsutveksling.altinnv3.dpv;

import lombok.Getter;
import org.springframework.http.HttpStatusCode;

@Getter
public class CorrespondenceApiException extends RuntimeException {

    private final HttpStatusCode statusCode;

    /**
     * Altinn's own error code from the response body (e.g. 1036 for InvalidResource), or null if there is none.
     */
    private final Integer errorCode;

    public CorrespondenceApiException() {
        this(null, null, null);
    }

    public CorrespondenceApiException(String message) {
        this(message, null, null);
    }

    public CorrespondenceApiException(String message, Throwable cause) {
        super(message, cause);
        this.statusCode = null;
        this.errorCode = null;
    }

    public CorrespondenceApiException(String message, HttpStatusCode statusCode) {
        this(message, statusCode, null);
    }

    public CorrespondenceApiException(String message, HttpStatusCode statusCode, Integer errorCode) {
        super(message);
        this.statusCode = statusCode;
        this.errorCode = errorCode;
    }

}
