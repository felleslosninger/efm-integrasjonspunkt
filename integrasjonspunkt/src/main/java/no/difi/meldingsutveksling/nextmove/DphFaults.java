package no.difi.meldingsutveksling.nextmove;

import lombok.experimental.UtilityClass;
import no.difi.meldingsutveksling.dph.client.DphException;
import no.difi.meldingsutveksling.dph.client.InvalidBusinessDocumentException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;

import java.util.HashSet;
import java.util.Set;

/**
 * Tells what an error when receiving a DPH message means for the message: whether it is a fault in the message itself,
 * so that the message is rejected, or an error that retrying may help.
 */
@UtilityClass
class DphFaults {

    /**
     * Client errors that may go away by themselves: authorization that is not in place yet, timeouts and throttling.
     */
    private static final Set<Integer> TEMPORARY_CLIENT_ERRORS = Set.of(401, 403, 408, 429);

    /**
     * Whether the error is a fault in the message itself, so that the message is rejected at once: the adapter answers
     * 422 with {@link DphException#INVALID_MESSAGE} or {@link DphException#INVALID_APPLICATION_RECEIPT}, e.g. for
     * invalid XML or a missing patient, or the business document is missing, has an unknown type, or lacks its
     * content.
     * <p>
     * Any other error is not about the message, and retrying may help: other errors from the adapter, which answers
     * 5xx when MSH is unavailable or answers with data it cannot read, errors on the connection to the adapter, e.g.
     * when the integrasjonspunkt and the adapter do not trust each other's certificates or disagree on the model of
     * the business document, which the adapter writes, and database errors, e.g. a conflict when another instance
     * received the same message at the same time.
     */
    static boolean isFaultInMessage(Throwable e) {
        return findFault(e) != null;
    }

    /**
     * @return the error that tells the fault in the message, if any
     */
    static DphException findFault(Throwable e) {
        InvalidBusinessDocumentException invalid = findCause(e, InvalidBusinessDocumentException.class);
        if (invalid != null) {
            return invalid;
        }
        DphException dphException = findCause(e, DphException.class);
        return dphException != null && dphException.isInvalidMessage() ? dphException : null;
    }

    /**
     * Whether the error tells that the message or business document is not found in MSH.
     */
    static boolean isNotFound(Throwable e) {
        return e instanceof DphException dphException && dphException.isNotFound();
    }

    /**
     * Whether the adapter refused the request, so that retrying it cannot help, unlike an authorization that is not
     * in place yet, a timeout or throttling.
     */
    static boolean isRefusedByAdapter(DphException e) {
        Integer statusCode = e.getStatusCode();
        return statusCode != null && statusCode >= 400 && statusCode < 500 && !TEMPORARY_CLIENT_ERRORS.contains(statusCode);
    }

    /**
     * Whether the database is unavailable, so that the step is retried instead of skipped.
     */
    static boolean isDatabaseUnavailable(Throwable e) {
        return findCause(e, TransientDataAccessException.class) != null
            || findCause(e, RecoverableDataAccessException.class) != null
            || findCause(e, DataAccessResourceFailureException.class) != null
            || findCause(e, CannotCreateTransactionException.class) != null;
    }

    private static <T extends Throwable> T findCause(Throwable e, Class<T> type) {
        Set<Throwable> seen = new HashSet<>();
        for (Throwable t = e; t != null && seen.add(t); t = t.getCause()) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
        }
        return null;
    }
}
