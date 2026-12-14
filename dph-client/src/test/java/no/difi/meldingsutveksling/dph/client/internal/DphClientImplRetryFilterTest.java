package no.difi.meldingsutveksling.dph.client.internal;

import no.difi.meldingsutveksling.dph.client.DphException;
import no.ks.fiks.hdir.FeilmeldingForApplikasjonskvittering;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.netty.http.client.PrematureCloseException;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies which failures {@link DphClientImpl} retries once on a new connection. The retry itself is verified against
 * WireMock in {@code DphClientRetryIT}.
 */
class DphClientImplRetryFilterTest {

    static Stream<Throwable> connectionClosedBeforeResponse() {
        return Stream.of(
            PrematureCloseException.TEST_EXCEPTION,
            // JDK (NIO) transport, e.g. on Windows
            new SocketException("Connection reset"),
            // Native epoll transport on Linux throws Errors.NativeIoException, an IOException but not a
            // SocketException. Not instantiated here, since that needs the native library.
            new IOException("recvAddress(..) failed with error(-104): Connection reset by peer"),
            new IOException("writevAddresses(..) failed: Broken pipe"));
    }

    @ParameterizedTest
    @MethodSource("connectionClosedBeforeResponse")
    void retriesWhenConnectionClosedBeforeResponse(Throwable cause) {
        assertThat(DphClientImpl.isConnectionClosedBeforeResponse(requestException(cause))).isTrue();
    }

    static Stream<Throwable> otherRequestFailures() {
        return Stream.of(
            // No connection was closed: the NHN adapter is most likely down
            new ConnectException("Connection refused"),
            new NoRouteToHostException("No route to host"),
            new SocketException("Network is unreachable"),
            new SocketTimeoutException("Read timed out"),
            new TimeoutException(),
            new IOException("Some other I/O error"),
            new IOException((String) null));
    }

    @ParameterizedTest
    @MethodSource("otherRequestFailures")
    void doesNotRetryOtherRequestFailures(Throwable cause) {
        assertThat(DphClientImpl.isConnectionClosedBeforeResponse(requestException(cause))).isFalse();
    }

    @Test
    void doesNotRetryWhenResponseWasReceived() {
        // Not wrapped in WebClientRequestException: something may already have been received
        assertThat(DphClientImpl.isConnectionClosedBeforeResponse(new SocketException("Connection reset"))).isFalse();
        assertThat(DphClientImpl.isConnectionClosedBeforeResponse(PrematureCloseException.TEST_EXCEPTION)).isFalse();
        assertThat(DphClientImpl.isConnectionClosedBeforeResponse(
            new DphException(FeilmeldingForApplikasjonskvittering.ANNEN_FEIL))).isFalse();
    }

    private static WebClientRequestException requestException(Throwable cause) {
        return new WebClientRequestException(cause, HttpMethod.GET, URI.create("https://nhn-adapter.example/notifications/unread"),
            new HttpHeaders());
    }
}
