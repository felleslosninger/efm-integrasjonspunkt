package no.difi.meldingsutveksling.exceptions;

import lombok.experimental.UtilityClass;
import no.difi.meldingsutveksling.altinnv3.dpo.BrokerApiException;
import no.difi.meldingsutveksling.altinnv3.dpv.CorrespondenceApiException;
import no.difi.meldingsutveksling.dpi.client.Blame;
import no.difi.meldingsutveksling.dpi.client.DpiException;
import no.difi.meldingsutveksling.ks.svarut.ws.SvarUtTransportException;
import no.ks.svarut.klient.SvarUtKlientException;
import org.eclipse.jetty.io.EofException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.io.EOFException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeoutException;

/**
 * Recognizes transient errors: failures that are expected to pass when the operation is retried, such as a network
 * error or a 5xx response from the other party.
 */
@UtilityClass
public class TransientErrors {

    static final int MAX_DESCRIPTION_LENGTH = 500;

    /**
     * Describes the first transient exception in the causal chain of {@code t} on one line, followed by the root cause
     * when that says something more. Whitespace is collapsed and the description is cut after
     * {@value #MAX_DESCRIPTION_LENGTH} characters.
     *
     * @return the description, or empty if no exception in the causal chain is transient
     */
    public static Optional<String> describe(Throwable t) {
        List<Throwable> causalChain = causalChain(t);
        return causalChain.stream()
                .filter(TransientErrors::isTransient)
                .findFirst()
                .map(transientCause -> describe(transientCause, causalChain.getLast()));
    }

    private static String describe(Throwable transientCause, Throwable rootCause) {
        String description = transientCause.toString();
        if (rootCause == transientCause
                || (rootCause.getMessage() != null && description.contains(rootCause.getMessage()))) {
            return oneLine(description);
        }
        return oneLine("%s (root cause: %s)".formatted(description, rootCause));
    }

    /**
     * The message can contain the response body from the other party, e.g. for DPI, which can span many lines.
     */
    private static String oneLine(String description) {
        String oneLine = description.strip().replaceAll("\\s+", " ");
        return oneLine.length() <= MAX_DESCRIPTION_LENGTH
                ? oneLine
                : oneLine.substring(0, MAX_DESCRIPTION_LENGTH) + "…";
    }

    private static List<Throwable> causalChain(Throwable t) {
        List<Throwable> chain = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = t; cause != null && seen.add(cause); cause = cause.getCause()) {
            chain.add(cause);
        }
        return chain;
    }

    private static boolean isTransient(Throwable t) {
        return switch (t) {
            // No response received: connection refused, reset or closed, DNS failure, timeout
            case WebClientRequestException e -> true;
            case ResourceAccessException e -> true;
            case SocketException e -> true;
            case SocketTimeoutException e -> true;
            case UnknownHostException e -> true;
            case TimeoutException e -> true;
            // DPF, REST: SvarUt closed the connection before it answered. The SvarUt client uses Jetty, which reports
            // this as Jetty's own EofException when it fails while writing the request (e.g. "Broken pipe"), and as
            // an EOFException from the Jetty client when it fails while reading the response. Other EOFExceptions,
            // e.g. from reading a truncated file, are not transient.
            case EofException e -> true;
            case EOFException e -> thrownByJettyClient(e);
            case WebClientResponseException e -> isTransient(e.getStatusCode());
            case RestClientResponseException e -> isTransient(e.getStatusCode());
            case DpiException e -> e.getBlame() == Blame.SERVER;
            // Error responses wrapped in the channel's own exception, without the original exception as cause
            case BrokerApiException e -> e.getStatusCode().map(TransientErrors::isTransient).orElse(false); // DPO
            case CorrespondenceApiException e -> isTransient(e.getStatusCode()); // DPV
            // DPF, REST: only when SvarUt answers with its own JSON error, the client does not keep the HTTP status
            case SvarUtKlientException e -> e.getErrorMessage() != null && isTransient(e.getErrorMessage().getStatus());
            case SvarUtTransportException e -> isTransient(e.getStatusCode()); // DPF, web service
            default -> false;
        };
    }

    private static boolean thrownByJettyClient(Throwable t) {
        StackTraceElement[] stackTrace = t.getStackTrace();
        return stackTrace.length > 0 && stackTrace[0].getClassName().startsWith("org.eclipse.jetty.client.");
    }

    private static boolean isTransient(HttpStatusCode status) {
        return status != null && isTransient(status.value());
    }

    private static boolean isTransient(Integer status) {
        return status != null && (status / 100 == 5
                || status == HttpStatus.REQUEST_TIMEOUT.value()
                || status == HttpStatus.TOO_MANY_REQUESTS.value());
    }
}
