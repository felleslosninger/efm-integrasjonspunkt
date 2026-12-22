package no.difi.meldingsutveksling.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.logstash.logback.marker.LogstashMarker;
import net.logstash.logback.marker.Markers;
import no.difi.meldingsutveksling.exceptions.HttpStatusCodeException;
import no.difi.meldingsutveksling.logging.MarkerFactory;
import no.difi.meldingsutveksling.serviceregistry.ServiceRegistryUnavailableException;
import org.springframework.context.MessageSource;
import org.springframework.context.NoSuchMessageException;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.DefaultHandlerExceptionResolver;
import org.springframework.web.util.DisconnectedClientHelper;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Component
@RequiredArgsConstructor
public class IntegrasjonspunktHandlerExceptionResolver extends DefaultHandlerExceptionResolver {

    private static final Set<String> READ_ONLY_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    private static final String MESSAGE_ID = "messageId";

    /**
     * After {@link IntegrasjonspunktErrorAttributes} ({@link Ordered#HIGHEST_PRECEDENCE}), which only keeps the
     * exception for the error response and does not resolve it, and before the resolvers of Spring MVC (order 0).
     * Otherwise Spring's own {@link DefaultHandlerExceptionResolver} answers exceptions such as invalid JSON or a body
     * that fails {@code @Valid}, and they never get here to be logged. There are no {@code @ExceptionHandler} methods or
     * {@code @ResponseStatus} exceptions in the application for Spring's other resolvers to handle.
     */
    static final int ORDER = -1;

    private final MessageSource messageSource;

    {
        setOrder(ORDER);
    }

    @Override
    protected ModelAndView doResolveException(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        ModelAndView result = resolve(request, response, handler, ex);
        if (result != null) {
            logRejectedRequest(request, response.getStatus(), ex);
        }
        return result;
    }

    private ModelAndView resolve(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        try {
            if (ex instanceof HttpStatusCodeException exception) {
                return handleHttpStatusCodeException(
                        exception, request, response);
            } else if (ex instanceof ConstraintViolationException exception) {
                return handleConstraintViolationException(
                        exception, response);
            } else if (isServiceRegistryUnavailable(ex)) {
                return handleServiceRegistryUnavailable(request, response);
            }
        } catch (EOFException e) {
            if (logger.isWarnEnabled()) {
                logger.warn("Handling of [" + ex.getClass().getName() + "] resulted in exception: " + e.getCause().getLocalizedMessage());
            }
        } catch (Exception handlerException) {
            if (logger.isWarnEnabled()) {
                logger.warn("Handling of [" + ex.getClass().getName() + "] resulted in exception", handlerException);
            }
        }

        return super.doResolveException(request, response, handler, ex);
    }

    @Override
    protected void logException(Exception ex, HttpServletRequest request) {
        // Other resolved exceptions are logged by logRejectedRequest, which knows the status sent to the client
        if (isServiceRegistryUnavailable(ex) && logger.isWarnEnabled()) {
            logger.warn(buildLogMessage(ex, request));
        }
    }

    /**
     * The client gets the reason for a rejected request in the response only. Without a line in the log, a message
     * that the client created but failed to upload files to or send, just ends up as LEVETID_UTLOPT, with nothing in
     * the log to say why.
     * <ul>
     * <li>4xx is logged as WARN, without stack trace. Not, though, for the exceptions of the integrasjonspunkt and
     * validation errors on GET, HEAD and OPTIONS: they are mostly lookups and polling, such as status for a message that
     * does not exist (yet), and a capabilities lookup has the national identity number of the receiver both in the
     * path and in the error. 4xx from Spring is logged for every method, as Spring did itself before
     * ({@code Resolved [...]}, then with the message of the exception).</li>
     * <li>5xx is logged as ERROR with stack trace, whatever the method.</li>
     * <li>Other statuses, such as 204 from peek when there is no message, are not logged, and neither is a client that
     * went away in the middle of the request (Spring keeps those out of the log too).</li>
     * </ul>
     * The path is logged as the pattern it matched (e.g. {@code /api/messages/out/{messageId}}), so that no identifier
     * from the path ends up in the log, apart from the messageId, which is also put in the {@code message_id} field.
     * The reason is the text sent to the client for the exceptions of the integrasjonspunkt. For validation errors
     * (constraint violations, and a body that fails {@code @Valid}), the fields and the message of the constraint are
     * logged, but not the rejected values or the object that was validated (a few constraint messages quote the value,
     * e.g. {@code OneOf}).
     * For other exceptions (from Spring) only the name of the exception is logged in the line, as their messages may
     * contain values from the request. For 5xx the stack trace has the message.
     */
    private void logRejectedRequest(HttpServletRequest request, int status, Exception ex) {
        if (status < 400 || isServiceRegistryUnavailable(ex) || DisconnectedClientHelper.isClientDisconnectedException(ex)) {
            return;
        }
        boolean serverError = status >= 500;
        boolean ownException = ex instanceof HttpStatusCodeException || ex instanceof ConstraintViolationException;
        if (!serverError && ownException && READ_ONLY_METHODS.contains(request.getMethod())) {
            return;
        }

        String messageId = messageIdFrom(request);
        LogstashMarker marker = messageId != null ? MarkerFactory.messageIdMarker(messageId) : Markers.empty();
        String forMessage = messageId != null ? " for message [id=%s]".formatted(messageId) : "";
        String reason = reasonFor(ex, request);

        if (serverError) {
            // A fault on our side: the stack trace is needed to find it
            log.error(marker, "Client request {} {}{} failed with {}: {}",
                    request.getMethod(), pathOf(request), forMessage, statusText(status), reason, ex);
        } else {
            log.warn(marker, "Client request {} {}{} rejected with {}: {}",
                    request.getMethod(), pathOf(request), forMessage, statusText(status), reason);
        }
    }

    private String reasonFor(Exception ex, HttpServletRequest request) {
        String reason;
        if (ex instanceof HttpStatusCodeException exception) {
            reason = getMessage(exception, request);
        } else if (ex instanceof ConstraintViolationException exception) {
            // Not the message: Asserter puts the whole validated object in it, e.g. the patient in a DPH message
            reason = describe(exception);
        } else if (ex instanceof BindingResult bindingResult) {
            // e.g. MethodArgumentNotValidException: its message has the rejected values, the errors on their own do not
            reason = "%s: %s".formatted(ex.getClass().getSimpleName(), bindingResult.getAllErrors().stream()
                    .map(IntegrasjonspunktHandlerExceptionResolver::describe)
                    .collect(Collectors.joining(", ")));
        } else {
            reason = ex.getClass().getSimpleName();
        }
        return sanitize(reason);
    }

    private static String describe(ConstraintViolationException ex) {
        if (ex.getConstraintViolations() == null || ex.getConstraintViolations().isEmpty()) {
            return ex.getClass().getSimpleName();
        }
        return "%s: %s".formatted(ex.getClass().getSimpleName(), ex.getConstraintViolations().stream()
                .map(violation -> "%s %s".formatted(violation.getPropertyPath(), violation.getMessage()))
                .sorted()
                .collect(Collectors.joining(", ")));
    }

    private static String describe(ObjectError error) {
        String name = error instanceof FieldError fieldError ? fieldError.getField() : error.getObjectName();
        return "%s %s".formatted(name, error.getDefaultMessage());
    }

    private static String messageIdFrom(HttpServletRequest request) {
        if (request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables
                && variables.get(MESSAGE_ID) instanceof String messageId) {
            return sanitize(messageId);
        }
        return null;
    }

    private static String pathOf(HttpServletRequest request) {
        if (request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String pattern) {
            return pattern;
        }
        // No handler matched, e.g. a wrong path or method: then the path itself is what the client needs to fix. It may
        // still have a national identity number in it, e.g. POST /api/capabilities/{receiverIdentifier}. The URI is not
        // decoded, so the digits may also be percent-encoded (%30-%39).
        return IDENTITY_NUMBER.matcher(sanitize(request.getRequestURI())).replaceAll("***********");
    }

    private static final Pattern IDENTITY_NUMBER = Pattern.compile("(?:\\d|%3\\d){11}");

    private static String statusText(int status) {
        HttpStatus httpStatus = HttpStatus.resolve(status);
        return httpStatus != null ? "%d %s".formatted(status, httpStatus.getReasonPhrase()) : String.valueOf(status);
    }

    // Values from the client - keep them from breaking up the log line, also in viewers that break lines on the
    // Unicode line and paragraph separators
    private static String sanitize(String value) {
        return value == null ? null : value.replaceAll("[\\p{Cntrl}\\u0085\\u2028\\u2029]", "_");
    }

    private ModelAndView handleConstraintViolationException(ConstraintViolationException ex, HttpServletResponse response) throws IOException {
        response.sendError(HttpStatus.BAD_REQUEST.value(), ex.getLocalizedMessage());
        return new ModelAndView();
    }

    private boolean isServiceRegistryUnavailable(Exception ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof ServiceRegistryUnavailableException) {
                return true;
            }
        }
        return false;
    }

    private ModelAndView handleServiceRegistryUnavailable(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String message = messageSource.getMessage(ServiceRegistryUnavailableException.class.getName(), null,
                "ServiceRegistry is temporarily unavailable. Please try again later.", request.getLocale());
        response.sendError(HttpStatus.SERVICE_UNAVAILABLE.value(), message);
        return new ModelAndView();
    }

    private ModelAndView handleHttpStatusCodeException(HttpStatusCodeException ex,
                                                       HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.sendError(ex.getStatusCode().value(), getMessage(ex, request));
        return new ModelAndView();
    }

    private String getMessage(HttpStatusCodeException ex, HttpServletRequest request) {
        try {
            return messageSource.getMessage(ex.getMessage(), ex.getArgs(), request.getLocale());
        } catch (NoSuchMessageException e) {
            return String.format("--%s-- %s", ex.getMessage(), Arrays.toString(ex.getArgs()));
        }
    }
}
