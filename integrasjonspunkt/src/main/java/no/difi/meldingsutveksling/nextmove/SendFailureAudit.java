package no.difi.meldingsutveksling.nextmove;

import lombok.experimental.UtilityClass;
import net.logstash.logback.marker.LogstashMarker;
import no.difi.meldingsutveksling.exceptions.TransientErrors;
import no.difi.meldingsutveksling.logging.Audit;

/**
 * Audit logs that sending a message from the internal queue failed.
 * <p>
 * The message is redelivered from the queue, so a transient failure (see {@link TransientErrors}) is logged as a
 * warning with the cause on one line, and the stack trace on debug ({@code logging.level.AUDIT=DEBUG}). Anything else
 * is logged as an error with stack trace.
 */
@UtilityClass
class SendFailureAudit {

    static void sendFailed(String text, LogstashMarker marker, Throwable e) {
        TransientErrors.describe(e).ifPresentOrElse(
                transientError -> {
                    Audit.warn("%s: %s".formatted(text, transientError), marker);
                    Audit.logger.debug(marker, text, e);
                },
                () -> Audit.error(text, marker, e));
    }
}
