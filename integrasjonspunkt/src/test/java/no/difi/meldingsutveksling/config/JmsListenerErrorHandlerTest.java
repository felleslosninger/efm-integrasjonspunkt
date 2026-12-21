package no.difi.meldingsutveksling.config;

import no.difi.meldingsutveksling.altinnv3.dpo.BrokerApiException;
import no.difi.meldingsutveksling.altinnv3.dpv.CorrespondenceApiException;
import no.difi.meldingsutveksling.dph.client.DphException;
import no.difi.meldingsutveksling.dpi.MeldingsformidlerException;
import no.difi.meldingsutveksling.dpi.client.Blame;
import no.difi.meldingsutveksling.dpi.client.DpiException;
import no.difi.meldingsutveksling.ks.svarut.ws.SvarUtTransportException;
import no.difi.meldingsutveksling.nextmove.NextMoveRuntimeException;
import no.ks.svarut.klient.ErrorMessage;
import no.ks.svarut.klient.SvarUtKlientException;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.io.EofException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jms.listener.adapter.ListenerExecutionFailedException;
import org.springframework.util.ErrorHandler;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.UndeclaredThrowableException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.springframework.http.HttpStatus.BAD_GATEWAY;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.GATEWAY_TIMEOUT;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.REQUEST_TIMEOUT;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;
import static org.springframework.http.HttpStatus.TOO_MANY_REQUESTS;
import static org.springframework.http.HttpStatus.UNAUTHORIZED;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT;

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

    /**
     * The exception chain a DPF message gets over REST when SvarUt closes the connection before it answers. The SvarUt
     * client uses Jetty, and the EOFException here is the one Jetty throws.
     */
    @Test
    void connectionClosedBeforeResponseToJettyClientIsLoggedAsWarningWithoutStackTrace() throws Exception {
        ExecutionException closedBeforeResponse = jettyRequestToServerThatClosesWithoutAnswering();
        Throwable listenerFailure = listenerFailure(new UndeclaredThrowableException(closedBeforeResponse,
                "TransactionCallback threw undeclared checked exception"));

        errorHandler.handleError(listenerFailure);

        assertThat(closedBeforeResponse).cause().isInstanceOf(EOFException.class);
        assertThat(loggedWarning()).startsWith("java.io.EOFException: ");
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
                // DPI: DpiClientErrorHandlerImpl keeps the response as cause
                dpiException(TOO_MANY_REQUESTS),
                dpiException(REQUEST_TIMEOUT),
                // DPO
                new BrokerApiException("Broker api error: 503 SERVICE_UNAVAILABLE", SERVICE_UNAVAILABLE),
                new BrokerApiException("Broker api error: 429 TOO_MANY_REQUESTS", TOO_MANY_REQUESTS),
                // DPV
                new CorrespondenceApiException("Correspondence api error: 502", BAD_GATEWAY),
                new CorrespondenceApiException("Correspondence api error: 408", REQUEST_TIMEOUT, null),
                // DPF, REST
                svarUtKlientException(500),
                svarUtKlientException(429),
                // DPF, REST: SvarUt closed the connection while the Jetty client was writing the request
                new UndeclaredThrowableException(new ExecutionException(new EofException(new IOException("Broken pipe")))),
                // DPF, web service
                new SvarUtTransportException("Service Unavailable [503]", SERVICE_UNAVAILABLE),
                new SvarUtTransportException("Gateway Timeout [504]", GATEWAY_TIMEOUT),
                // DPH: DphClientErrorHandlerImpl keeps the response as cause
                dphException(SERVICE_UNAVAILABLE),
                dphException(TOO_MANY_REQUESTS));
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
                dpiException(BAD_REQUEST),
                new IllegalStateException(new IOException("No such file")),
                // Not from Jetty, e.g. a truncated file
                new IllegalStateException(new EOFException("Unexpected end of ZLIB input stream")),
                new NullPointerException(),
                // DPO
                new BrokerApiException("Broker api error: 400 BAD_REQUEST", BAD_REQUEST),
                new BrokerApiException("Broker api error: 403 FORBIDDEN", FORBIDDEN),
                new BrokerApiException("Error while initializing file transfer. Result from initialize call to Altinn was null."),
                // DPV
                new CorrespondenceApiException("Correspondence api error: 400", BAD_REQUEST, 1036),
                new CorrespondenceApiException("Correspondence api error: 404", NOT_FOUND),
                new CorrespondenceApiException("Error when sending message to Altinn, response was null"),
                // DPF, REST
                svarUtKlientException(400),
                svarUtKlientException(403),
                svarUtKlientException(null),
                // DPF, web service
                new SvarUtTransportException("Unauthorized [401]", UNAUTHORIZED),
                new SvarUtTransportException("Not Found [404]", NOT_FOUND),
                // DPH
                dphException(BAD_REQUEST),
                dphException(UNPROCESSABLE_CONTENT),
                new DphException("E", "No status"));
    }

    /**
     * As DpiClientErrorHandlerImpl creates it for an error response from corner 2.
     */
    private static DpiException dpiException(HttpStatus status) {
        WebClientResponseException response = WebClientResponseException.create(status.value(),
                status.getReasonPhrase(), HttpHeaders.EMPTY, new byte[0], null);
        return new DpiException(response.getMessage(), response,
                status.is5xxServerError() ? Blame.SERVER : Blame.CLIENT);
    }

    private static DphException dphException(HttpStatus status) {
        WebClientResponseException response = WebClientResponseException.create(status.value(),
                status.getReasonPhrase(), HttpHeaders.EMPTY, new byte[0], null);
        return new DphException("E", response.getMessage(), status.value(), response);
    }

    private static SvarUtKlientException svarUtKlientException(Integer status) {
        return new SvarUtKlientException(new ErrorMessage(null, status, "Error", null, "/api/v3/forsendelser",
                null, "SvarUt answered " + status, null, Map.of()));
    }

    private static ExecutionException jettyRequestToServerThatClosesWithoutAnswering() throws Exception {
        HttpClient httpClient = new HttpClient();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread.ofVirtual().start(() -> {
                try (Socket socket = server.accept()) {
                    readRequestHeaders(socket.getInputStream());
                } catch (IOException e) {
                    // The request fails anyway
                }
            });
            httpClient.start();
            try {
                // URI puts an IPv6 loopback address in brackets
                httpClient.newRequest(new URI("http", null, InetAddress.getLoopbackAddress().getHostAddress(),
                                server.getLocalPort(), "/", null, null))
                        .timeout(10, TimeUnit.SECONDS)
                        .send();
            } catch (ExecutionException e) {
                return e;
            }
            throw new AssertionError("The request did not fail");
        } finally {
            httpClient.stop();
        }
    }

    private static void readRequestHeaders(InputStream in) throws IOException {
        int matched = 0;
        byte[] endOfHeaders = {'\r', '\n', '\r', '\n'};
        while (matched < endOfHeaders.length) {
            int b = in.read();
            if (b == -1) {
                return;
            }
            matched = b == endOfHeaders[matched] ? matched + 1 : (b == '\r' ? 1 : 0);
        }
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
