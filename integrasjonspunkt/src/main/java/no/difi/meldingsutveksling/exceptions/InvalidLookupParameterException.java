package no.difi.meldingsutveksling.exceptions;

import org.springframework.http.HttpStatus;

public class InvalidLookupParameterException extends HttpStatusCodeException {

    public InvalidLookupParameterException(String errorDescription) {
        super(HttpStatus.BAD_REQUEST, InvalidLookupParameterException.class.getName(), errorDescription);
    }
}
