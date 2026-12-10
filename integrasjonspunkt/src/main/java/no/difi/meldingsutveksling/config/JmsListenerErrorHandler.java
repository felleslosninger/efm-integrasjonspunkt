package no.difi.meldingsutveksling.config;

import lombok.RequiredArgsConstructor;
import no.difi.meldingsutveksling.altinnv3.dpo.BrokerApiException;
import no.difi.meldingsutveksling.altinnv3.dpv.CorrespondenceApiException;
import no.difi.meldingsutveksling.dpi.client.Blame;
import no.difi.meldingsutveksling.dpi.client.DpiException;
import no.difi.meldingsutveksling.ks.svarut.ws.SvarUtTransportException;
import no.ks.svarut.klient.SvarUtKlientException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.scheduling.support.TaskUtils;
import org.springframework.util.ErrorHandler;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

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
 * Logs exceptions from the JMS listeners without propagating them, see {@link JmsConfiguration#myJmsContainerFactory}.
 * <p>
 * A failed message is redelivered according to the redelivery policy. A transient failure, such as a network error or
 * a 5xx response from the other party, is therefore expected to pass and is logged as a warning without stack trace
 * (the stack trace is logged on debug). Anything else is logged as an error with stack trace.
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
        List<Throwable> causalChain = causalChain(t);
        Optional<Throwable> transientCause = causalChain.stream().filter(JmsListenerErrorHandler::isTransient).findFirst();
        if (transientCause.isPresent()) {
            log.warn("Transient error in JMS listener, the message is redelivered according to the redelivery policy: {}",
                    describe(transientCause.get(), causalChain.getLast()));
            log.debug("Transient error in JMS listener", t);
        } else {
            fallback.handleError(t);
        }
    }

    /**
     * The transient exception, followed by the root cause when that says something more.
     */
    private static String describe(Throwable transientCause, Throwable rootCause) {
        String description = transientCause.toString();
        if (rootCause == transientCause
                || (rootCause.getMessage() != null && description.contains(rootCause.getMessage()))) {
            return description;
        }
        return "%s (root cause: %s)".formatted(description, rootCause);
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
            case WebClientResponseException e -> isTransient(e.getStatusCode());
            case RestClientResponseException e -> isTransient(e.getStatusCode());
            case DpiException e -> e.getBlame() == Blame.SERVER;
            // Error responses wrapped in the channel's own exception, without the original exception as cause
            case BrokerApiException e -> isTransient(e.getStatusCode()); // DPO
            case CorrespondenceApiException e -> isTransient(e.getStatusCode()); // DPV
            // DPF, REST: only when SvarUt answers with its own JSON error, the client does not keep the HTTP status
            case SvarUtKlientException e -> isTransient(e.getErrorMessage().getStatus());
            case SvarUtTransportException e -> isTransient(e.getStatusCode()); // DPF, web service
            default -> false;
        };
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
