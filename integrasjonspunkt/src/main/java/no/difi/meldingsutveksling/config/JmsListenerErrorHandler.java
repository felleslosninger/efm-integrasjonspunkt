package no.difi.meldingsutveksling.config;

import lombok.RequiredArgsConstructor;
import no.difi.meldingsutveksling.exceptions.TransientErrors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.support.TaskUtils;
import org.springframework.util.ErrorHandler;

import java.util.Optional;

/**
 * Logs exceptions from the JMS listeners without propagating them, see {@link JmsConfiguration#myJmsContainerFactory}.
 * <p>
 * A failed message is redelivered according to the redelivery policy. A transient failure (see {@link TransientErrors})
 * is therefore expected to pass and is logged as a warning without stack trace (the stack trace is logged on debug).
 * Anything else is logged as an error with stack trace.
 */
@RequiredArgsConstructor
public class JmsListenerErrorHandler implements ErrorHandler {

    // Not @Slf4j: the test passes in the logger and the fallback, since log output can not be captured reliably
    // while test classes run concurrently.
    private final Logger log;
    private final ErrorHandler fallback;

    public JmsListenerErrorHandler() {
        this(LoggerFactory.getLogger(JmsListenerErrorHandler.class), TaskUtils.LOG_AND_SUPPRESS_ERROR_HANDLER);
    }

    @Override
    public void handleError(Throwable t) {
        Optional<String> transientError = TransientErrors.describe(t);
        if (transientError.isPresent()) {
            log.warn("Transient error in JMS listener, the message is redelivered according to the redelivery policy: {}",
                    transientError.get());
            log.debug("Transient error in JMS listener", t);
        } else {
            fallback.handleError(t);
        }
    }
}
