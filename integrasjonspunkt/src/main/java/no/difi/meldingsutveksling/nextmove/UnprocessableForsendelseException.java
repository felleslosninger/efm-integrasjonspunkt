package no.difi.meldingsutveksling.nextmove;

/**
 * The content of a forsendelse from SvarInn cannot be converted, and will fail the same way every time it is received.
 * Only thrown where a value the sender has given in the forsendelse is checked, never for transient failures like network
 * or database errors, or for failures that could be caused by Fiks, configuration or a bug in this application.
 * The message is sent to Fiks.
 */
public class UnprocessableForsendelseException extends RuntimeException {

    public UnprocessableForsendelseException(String message) {
        super(message);
    }

    public UnprocessableForsendelseException(String message, Throwable cause) {
        super(message, cause);
    }
}
