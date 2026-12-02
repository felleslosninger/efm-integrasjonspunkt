package no.difi.meldingsutveksling.nextmove;

/**
 * The DPH notification cannot be handled yet, and is retried on the next poll.
 */
final class DphRetryLaterException extends RuntimeException {
    DphRetryLaterException(String message, Throwable cause) {
        super(message, cause);
    }
}
