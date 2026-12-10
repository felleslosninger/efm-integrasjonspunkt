package no.difi.meldingsutveksling.config;

import no.difi.meldingsutveksling.altinnv3.dpo.BrokerApiException;
import no.difi.meldingsutveksling.dpi.MeldingsformidlerException;
import no.difi.meldingsutveksling.dpi.client.Blame;
import no.difi.meldingsutveksling.dpi.client.DpiException;
import no.difi.meldingsutveksling.nextmove.NextMoveRuntimeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.jms.listener.adapter.ListenerExecutionFailedException;
import org.springframework.util.ErrorHandler;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.REQUEST_TIMEOUT;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;
import static org.springframework.http.HttpStatus.TOO_MANY_REQUESTS;
import static org.springframework.http.HttpStatus.UNAUTHORIZED;

class JmsListenerErrorHandlerTest {

    private final Logger log = mock(Logger.class);
    private final ErrorHandler fallback = mock(ErrorHandler.class);
    private final JmsListenerErrorHandler errorHandler = new JmsListenerErrorHandler(log, fallback);

    /**
     * The exception chain a DPI message gets when corner 2 closes the connection while the message is uploaded.
     */
    @Test
    void connectionClosedWhileSendingIsLoggedAsWarningWithoutStackTrace() {
        IOException closed = new IOException("Connection has been closed BEFORE response, while sending request body");
        WebClientRequestException requestException = new WebClientRequestException(closed, HttpMethod.POST,
                URI.create("https://corner2.example/api/v2/dpi/messages/out"), HttpHeaders.EMPTY);
        Throwable listenerFailure = listenerFailure(new MeldingsformidlerException("Send DPI message failed!",
                new DpiException("Sending failed!", requestException, Blame.CLIENT)));

        errorHandler.handleError(listenerFailure);

        assertThat(loggedWarning())
                .isEqualTo("org.springframework.web.reactive.function.client.WebClientRequestException: "
                        + "Connection has been closed BEFORE response, while sending request body");
        // The stack trace is only logged on debug
        verify(log).debug(anyString(), eq(listenerFailure));
        verifyNoMoreInteractions(log);
        verifyNoInteractions(fallback);
    }

    @Test
    void rootCauseIsIncludedWhenItSaysMoreThanTheTransientException() {
        errorHandler.handleError(listenerFailure(new ResourceAccessException("I/O error on POST request",
                new ConnectException("Connection refused"))));

        assertThat(loggedWarning()).isEqualTo("org.springframework.web.client.ResourceAccessException: "
                + "I/O error on POST request (root cause: java.net.ConnectException: Connection refused)");
    }

    @ParameterizedTest
    @MethodSource("transientErrors")
    void transientErrorsAreLoggedAsWarning(Exception transientError) {
        errorHandler.handleError(listenerFailure(transientError));

        assertThat(loggedWarning()).isNotBlank();
        verifyNoInteractions(fallback);
    }

    static Stream<Exception> transientErrors() {
        return Stream.of(
                new IllegalStateException(new ConnectException("Connection refused")),
                new IllegalStateException(new SocketTimeoutException("Read timed out")),
                new IllegalStateException(new UnknownHostException("corner2.example")),
                new IllegalStateException(new TimeoutException("Did not observe any item or terminal signal")),
                new HttpServerErrorException(SERVICE_UNAVAILABLE),
                new HttpClientErrorException(TOO_MANY_REQUESTS),
                WebClientResponseException.create(REQUEST_TIMEOUT.value(), "Request Timeout", HttpHeaders.EMPTY, new byte[0], null),
                new DpiException("500 Internal Server Error", Blame.SERVER),
                new BrokerApiException("Broker api error", HttpStatusCode.valueOf(503)));
    }

    @ParameterizedTest
    @MethodSource("otherErrors")
    void otherErrorsAreLeftToTheDefaultErrorHandler(Exception error) {
        Throwable listenerFailure = listenerFailure(error);

        errorHandler.handleError(listenerFailure);

        verify(fallback).handleError(listenerFailure);
        verifyNoInteractions(log);
    }

    static Stream<Exception> otherErrors() {
        return Stream.of(
                new HttpClientErrorException(BAD_REQUEST),
                new HttpClientErrorException(UNAUTHORIZED),
                new DpiException("400 Bad Request", Blame.CLIENT),
                new BrokerApiException("Broker api error", HttpStatusCode.valueOf(403)),
                new IllegalStateException(new IOException("No such file")),
                new NullPointerException());
    }

    private String loggedWarning() {
        ArgumentCaptor<Object> description = ArgumentCaptor.forClass(Object.class);
        verify(log).warn(anyString(), description.capture());
        return description.getValue().toString();
    }

    private static Throwable listenerFailure(Exception cause) {
        return new ListenerExecutionFailedException("Listener method threw exception",
                new NextMoveRuntimeException("Unable to send NextMove message", cause));
    }
}
