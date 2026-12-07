package no.difi.meldingsutveksling.exceptions;

import org.springframework.http.HttpStatus;

public class MissingDpoSystemUserException extends HttpStatusCodeException {

    public MissingDpoSystemUserException(String sender) {
        super(HttpStatus.BAD_REQUEST, MissingDpoSystemUserException.class.getName(), sender);
    }

}
