package no.difi.meldingsutveksling.serviceregistry;

import lombok.Getter;

/**
 * Service Registry rejected the lookup with 400 Bad Request, e.g. "Invalid value for 'identifier'".
 * <p>
 * This is caused by the parameters the client supplied, not by a technical failure, so it should be reported back to
 * the client and logged without a stack trace.
 */
@Getter
public class ServiceRegistryBadRequestException extends ServiceRegistryLookupException {

    /**
     * The error description from Service Registry, or the http status text if the response has no error description or could not be parsed.
     */
    private final String errorDescription;

    public ServiceRegistryBadRequestException(String message, String errorDescription, Exception cause) {
        super(message, cause);
        this.errorDescription = errorDescription;
    }
}
