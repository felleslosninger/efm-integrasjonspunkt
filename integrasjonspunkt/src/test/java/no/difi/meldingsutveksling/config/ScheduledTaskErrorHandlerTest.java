package no.difi.meldingsutveksling.config;

import org.apache.hc.core5.http.ConnectionRequestTimeoutException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.ErrorHandler;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.springframework.http.HttpStatus.UNAUTHORIZED;

/**
 * Which errors are transient is tested in {@link no.difi.meldingsutveksling.exceptions.TransientErrorsTest} and
 * {@link JmsListenerErrorHandlerTest}.
 */
class ScheduledTaskErrorHandlerTest {

    private final Logger log = mock(Logger.class);
    private final ErrorHandler fallback = mock(ErrorHandler.class);
    private final ScheduledTaskErrorHandler errorHandler = new ScheduledTaskErrorHandler(log, fallback);

    /**
     * The exception the DPF polling gets when the HTTP client does not get a free connection to SvarInn from its connection
     * pool within the timeout.
     */
    @Test
    void timeoutWhilePollingIsLoggedAsWarningWithoutStackTrace() {
        Exception pollingFailure = new ResourceAccessException(
                "I/O error on GET request for \"https://svarut.ks.no/tjenester/svarinn/mottaker/hentNyeForsendelser\": "
                        + "Timeout deadline: 180000 MILLISECONDS, actual: 180001 MILLISECONDS",
                new ConnectionRequestTimeoutException("Timeout deadline: 180000 MILLISECONDS, actual: 180001 MILLISECONDS"));

        errorHandler.handleError(pollingFailure);

        ArgumentCaptor<Object> description = ArgumentCaptor.forClass(Object.class);
        verify(log).warn(anyString(), description.capture());
        assertThat(description.getValue()).hasToString("org.springframework.web.client.ResourceAccessException: "
                + "I/O error on GET request for \"https://svarut.ks.no/tjenester/svarinn/mottaker/hentNyeForsendelser\": "
                + "Timeout deadline: 180000 MILLISECONDS, actual: 180001 MILLISECONDS");
        // The stack trace is only logged on debug
        verify(log).debug(anyString(), eq(pollingFailure));
        verifyNoMoreInteractions(log);
        verifyNoInteractions(fallback);
    }

    @Test
    void otherErrorsAreLeftToTheDefaultErrorHandler() {
        Exception error = new HttpClientErrorException(UNAUTHORIZED);

        errorHandler.handleError(error);

        verify(fallback).handleError(error);
        verifyNoInteractions(log);
    }

    @Test
    void scheduledTasksAreHandedToTheErrorHandlerAndRunAgain() {
        ErrorHandler handler = mock(ErrorHandler.class);
        ThreadPoolTaskScheduler scheduler = TaskSchedulerConfiguration.createTaskScheduler(handler);
        scheduler.initialize();
        try {
            ResourceAccessException failure = new ResourceAccessException("Expected by the test");
            scheduler.scheduleWithFixedDelay(() -> {
                throw failure;
            }, Duration.ofMillis(10));

            verify(handler, timeout(5000).atLeast(2)).handleError(failure);
        } finally {
            scheduler.shutdown();
        }
    }
}
