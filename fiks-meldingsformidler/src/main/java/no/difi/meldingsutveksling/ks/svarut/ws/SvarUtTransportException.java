package no.difi.meldingsutveksling.ks.svarut.ws;

import lombok.Getter;
import org.springframework.http.HttpStatusCode;
import org.springframework.ws.client.WebServiceTransportException;

/**
 * An error response from SvarUt that is not a SOAP fault, e.g. 503 from a proxy in front of SvarUt. Unlike
 * {@link WebServiceTransportException} it keeps the HTTP status, so that it can be told whether the error is
 * transient.
 */
@Getter
public class SvarUtTransportException extends WebServiceTransportException {

    private final HttpStatusCode statusCode;

    public SvarUtTransportException(String message, HttpStatusCode statusCode) {
        super(message);
        this.statusCode = statusCode;
    }
}
