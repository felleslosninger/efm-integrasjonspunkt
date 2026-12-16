package no.difi.meldingsutveksling.config;

import lombok.RequiredArgsConstructor;
import no.difi.meldingsutveksling.exceptions.TransientErrors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.support.TaskUtils;
import org.springframework.util.ErrorHandler;

import java.util.Optional;

/**
 * Logs exceptions from the scheduled tasks, e.g. the polling for new messages, see
 * {@link TaskSchedulerConfiguration#threadPoolTaskScheduler}.
 * <p>
 * A scheduled task runs again at its next scheduled time. A transient failure (see {@link TransientErrors}) is
 * therefore expected to pass and is logged as a warning without stack trace (the stack trace is logged on debug).
 * Anything else is logged as an error with stack trace, as Spring does by default for scheduled tasks.
 * <p>
 * The {@code @Async} methods that run on the same scheduler are not affected: Spring hands their exceptions to the
 * {@link org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler} before they reach this error handler.
 */
@RequiredArgsConstructor
public class ScheduledTaskErrorHandler implements ErrorHandler {

    // Not @Slf4j: the test passes in the logger and the fallback, since log output can not be captured reliably
    // while test classes run concurrently.
    private final Logger log;
    private final ErrorHandler fallback;

    public ScheduledTaskErrorHandler() {
        this(LoggerFactory.getLogger(ScheduledTaskErrorHandler.class), TaskUtils.LOG_AND_SUPPRESS_ERROR_HANDLER);
    }

    @Override
    public void handleError(Throwable t) {
        Optional<String> transientError = TransientErrors.describe(t);
        if (transientError.isPresent()) {
            log.warn("Transient error in scheduled task, the task runs again at its next scheduled time: {}",
                    transientError.get());
            log.debug("Transient error in scheduled task", t);
        } else {
            fallback.handleError(t);
        }
    }
}
