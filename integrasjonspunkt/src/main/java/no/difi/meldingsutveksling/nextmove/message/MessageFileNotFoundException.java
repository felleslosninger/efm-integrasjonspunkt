package no.difi.meldingsutveksling.nextmove.message;

import jakarta.persistence.PersistenceException;

/**
 * A file that belongs to a message is not in the message store. Retrying the read will not help: the file has been
 * deleted, or was never stored.
 * <p>
 * Extends {@link PersistenceException}, which is what was thrown before, so that existing handlers still apply.
 */
public class MessageFileNotFoundException extends PersistenceException {

    public MessageFileNotFoundException(String messageId, String filename) {
        super("Entry for messageId=%s, filename=%s not found in database".formatted(messageId, filename));
    }
}
