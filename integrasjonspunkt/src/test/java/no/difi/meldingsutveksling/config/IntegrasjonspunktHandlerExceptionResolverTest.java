package no.difi.meldingsutveksling.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validation;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import no.difi.meldingsutveksling.domain.MeldingsUtvekslingRuntimeException;
import no.difi.meldingsutveksling.exceptions.MessageNotFoundException;
import no.difi.meldingsutveksling.exceptions.MessagePersistException;
import no.difi.meldingsutveksling.exceptions.MissingPrimaryDocumentException;
import no.difi.meldingsutveksling.exceptions.NoContentException;
import no.difi.meldingsutveksling.serviceregistry.ServiceRegistryUnavailableException;
import no.difi.meldingsutveksling.validation.Asserter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.slf4j.LoggerFactory;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.ModelAndView;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

// The log appender is on a shared logger, and a Spring context starting in another test class resets Logback and
// removes it: so no other test class may run at the same time
@Isolated
class IntegrasjonspunktHandlerExceptionResolverTest {

    private static final String MESSAGE = "ServiceRegistry is temporarily unavailable. Please try again later.";
    private static final String MESSAGE_ID = "0d1f2ac9-20b9-4d74-a35a-93a5a5903c7d";
    private static final String MESSAGE_PATTERN = "/api/messages/out/{messageId}";
    private static final String MISSING_PRIMARY_DOCUMENT = "Missing a primary document. Please specify the hoveddokument property"
            + " in the business message and verify that is equal to one of the filenames.";

    private final IntegrasjonspunktHandlerExceptionResolver resolver = new IntegrasjonspunktHandlerExceptionResolver(messageSource());

    private Logger logger;
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    // The real messages, so that the tests see what the client and the log get
    private static ResourceBundleMessageSource messageSource() {
        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding("UTF-8");
        return messageSource;
    }

    @BeforeEach
    void attachAppender() {
        // Not in a field initializer: with tests in parallel, SLF4J may not be initialized yet and give a SubstituteLogger
        logger = (Logger) LoggerFactory.getLogger(IntegrasjonspunktHandlerExceptionResolver.class);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
    }

    @Test
    void serviceRegistryUnavailableGives503() {
        MockHttpServletResponse response = resolve(serviceRegistryUnavailable());

        assertThat(response.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
        assertThat(response.getErrorMessage()).isEqualTo(MESSAGE);
    }

    @Test
    void wrappedServiceRegistryUnavailableGives503() {
        MockHttpServletResponse response = resolve(new MeldingsUtvekslingRuntimeException(serviceRegistryUnavailable()));

        assertThat(response.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
        assertThat(response.getErrorMessage()).isEqualTo(MESSAGE);
    }

    @Test
    void serviceRegistryUnavailableIsOnlyLoggedOnceAsWarn() {
        resolve(request("POST", "/api/messages/out", null), serviceRegistryUnavailable());

        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).doesNotStartWith("Client request");
        });
    }

    @Test
    void otherRuntimeExceptionsAreNotHandled() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setPreferredLocales(List.of(Locale.getDefault()));
        MockHttpServletResponse response = new MockHttpServletResponse();

        ModelAndView modelAndView = resolver.resolveException(request, response, null, new IllegalStateException("boom"));

        assertThat(modelAndView).isNull();
        assertThat(response.getStatus()).isEqualTo(HttpStatus.OK.value());
        assertThat(appender.list).isEmpty();
    }

    @Test
    void rejectedSendIsLoggedAsWarnWithTheReasonGivenToTheClient() {
        MockHttpServletResponse response = resolve(request("POST", MESSAGE_PATTERN, MESSAGE_ID), new MissingPrimaryDocumentException());

        assertThat(response.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).isEqualTo(
                    "Client request POST /api/messages/out/{messageId} for message [id=%s] rejected with 400 Bad Request: %s"
                            .formatted(MESSAGE_ID, MISSING_PRIMARY_DOCUMENT));
            assertThat(event.getThrowableProxy()).isNull();
            assertThat(event.getMarkerList()).singleElement().asString().contains(MESSAGE_ID);
        });
    }

    @Test
    void rejectedRequestWithoutMessageIdInThePathIsLoggedWithoutIt() {
        resolve(request("POST", "/api/messages/out", null), new MissingPrimaryDocumentException());

        assertThat(appender.list).singleElement()
                .extracting(ILoggingEvent::getFormattedMessage)
                .isEqualTo("Client request POST /api/messages/out rejected with 400 Bad Request: " + MISSING_PRIMARY_DOCUMENT);
    }

    @Test
    void validationErrorIsLoggedWithFieldsAndMessagesButNotTheValidatedObject() {
        Patient patient = new Patient("12345678901", null);
        ConstraintViolationException ex = assertThrows(ConstraintViolationException.class,
                () -> new Asserter(Validation.buildDefaultValidatorFactory().getValidator()).isValid(patient));
        assertThat(ex.getMessage()).contains("Ola Nordmann");

        resolve(request("POST", "/api/messages/out", null), ex);

        // The messages of the constraints depend on the locale of the JVM
        assertThat(appender.list).singleElement()
                .extracting(ILoggingEvent::getFormattedMessage)
                .asString()
                .startsWith("Client request POST /api/messages/out rejected with 400 Bad Request: ConstraintViolationException: lastName ")
                .contains(", nationalIdentityNumber ")
                .doesNotContain("Ola Nordmann", "12345678901", "Patient");
    }

    @Test
    void validationErrorWithoutViolationsIsLoggedWithItsNameOnly() {
        resolve(request("POST", "/api/messages/out", null), new ConstraintViolationException("createMessage.sbd: must not be null", Set.of()));

        assertThat(appender.list).singleElement()
                .extracting(ILoggingEvent::getFormattedMessage)
                .isEqualTo("Client request POST /api/messages/out rejected with 400 Bad Request: ConstraintViolationException");
    }

    record Patient(@Size(max = 10) String nationalIdentityNumber, @NotNull String lastName) {
        @Override
        public String toString() {
            return "Patient[nationalIdentityNumber=%s, name=Ola Nordmann]".formatted(nationalIdentityNumber);
        }
    }

    @Test
    void rejectedUploadToUnknownMessageIsLogged() {
        MockHttpServletResponse response = resolve(request("PUT", MESSAGE_PATTERN, MESSAGE_ID), new MessageNotFoundException(MESSAGE_ID));

        assertThat(response.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(appender.list).singleElement()
                .extracting(ILoggingEvent::getFormattedMessage)
                .isEqualTo("Client request PUT /api/messages/out/{messageId} for message [id=%s] rejected with 404 Not Found: Message with messageId = %s was not found"
                        .formatted(MESSAGE_ID, MESSAGE_ID));
    }

    @Test
    void rejectedReadIsNotLogged() {
        resolve(request("GET", MESSAGE_PATTERN, MESSAGE_ID), new MessageNotFoundException(MESSAGE_ID));

        assertThat(appender.list).isEmpty();
    }

    @Test
    void noContentIsNotLogged() {
        MockHttpServletResponse response = resolve(request("GET", "/api/messages/in/peek", null), new NoContentException());

        assertThat(response.getStatus()).isEqualTo(HttpStatus.NO_CONTENT.value());
        assertThat(appender.list).isEmpty();
    }

    @Test
    void serverErrorIsLoggedAsErrorWithStackTraceAndCause() {
        IOException cause = new IOException("disk full");
        MockHttpServletResponse response = resolve(request("PUT", MESSAGE_PATTERN, MESSAGE_ID), new MessagePersistException("vedtak.pdf", cause));

        assertThat(response.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.value());
        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).isEqualTo(
                    "Client request PUT /api/messages/out/{messageId} for message [id=%s] failed with 500 Internal Server Error: Could not persist file named 'vedtak.pdf'"
                            .formatted(MESSAGE_ID));
            assertThat(event.getThrowableProxy().getClassName()).isEqualTo(MessagePersistException.class.getName());
            assertThat(event.getThrowableProxy().getCause().getMessage()).isEqualTo("disk full");
        });
    }

    @Test
    void serverErrorOnReadIsLogged() {
        resolve(request("GET", MESSAGE_PATTERN, MESSAGE_ID), new MessagePersistException("vedtak.pdf"));

        assertThat(appender.list).singleElement()
                .extracting(ILoggingEvent::getLevel)
                .isEqualTo(Level.ERROR);
    }

    @Test
    void springExceptionIsLoggedWithItsNameOnly() {
        HttpMessageNotReadableException ex = new HttpMessageNotReadableException(
                "JSON parse error: Cannot deserialize value \"12345678901\"", new MockHttpInputMessage(new byte[0]));

        MockHttpServletResponse response = resolve(request("POST", "/api/messages/out", null), ex);

        assertThat(response.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(appender.list).singleElement()
                .extracting(ILoggingEvent::getFormattedMessage)
                .isEqualTo("Client request POST /api/messages/out rejected with 400 Bad Request: HttpMessageNotReadableException");
    }

    @Test
    void springServerErrorIsLoggedWithItsNameAndStackTrace() {
        HttpMessageNotWritableException ex = new HttpMessageNotWritableException("Could not write JSON: Infinite recursion");

        MockHttpServletResponse response = resolve(request("GET", MESSAGE_PATTERN, MESSAGE_ID), ex);

        assertThat(response.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.value());
        assertThat(appender.list).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).endsWith("failed with 500 Internal Server Error: HttpMessageNotWritableException");
            assertThat(event.getThrowableProxy().getClassName()).isEqualTo(HttpMessageNotWritableException.class.getName());
        });
    }

    @Test
    void springExceptionOnReadIsLogged() {
        MockHttpServletResponse response = resolve(request("GET", "/api/messages/in/peek", null),
                new MissingServletRequestParameterException("serviceIdentifier", "String"));

        assertThat(response.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(appender.list).singleElement()
                .extracting(ILoggingEvent::getFormattedMessage)
                .isEqualTo("Client request GET /api/messages/in/peek rejected with 400 Bad Request: MissingServletRequestParameterException");
    }

    @Test
    void clientThatWentAwayIsNotLogged() {
        HttpMessageNotReadableException ex = new HttpMessageNotReadableException("I/O error while reading input message",
                new IOException("Connection reset by peer"), new MockHttpInputMessage(new byte[0]));

        resolve(request("POST", "/api/messages/out", null), ex);

        assertThat(appender.list).isEmpty();
    }

    @Test
    void pathIsLoggedWhenNoHandlerMatched() {
        MockHttpServletRequest request = request("POST", null, null);
        request.setRequestURI("/api/message/out\n/x");

        resolve(request, new MissingPrimaryDocumentException());

        assertThat(appender.list).singleElement()
                .extracting(ILoggingEvent::getFormattedMessage)
                .isEqualTo("Client request POST /api/message/out_/x rejected with 400 Bad Request: " + MISSING_PRIMARY_DOCUMENT);
    }

    @Test
    void nationalIdentityNumberInUnmatchedPathIsMasked() {
        MockHttpServletRequest request = request("POST", null, null);
        request.setRequestURI("/api/capabilities/12345678901");

        resolve(request, new HttpRequestMethodNotSupportedException("POST"));

        assertThat(appender.list).singleElement()
                .extracting(ILoggingEvent::getFormattedMessage)
                .isEqualTo("Client request POST /api/capabilities/*********** rejected with 405 Method Not Allowed: HttpRequestMethodNotSupportedException");
    }

    @Test
    void percentEncodedNationalIdentityNumberInUnmatchedPathIsMasked() {
        MockHttpServletRequest request = request("POST", null, null);
        request.setRequestURI("/api/capabilities/%31%32%33%34%35678%39%30%31/x");

        resolve(request, new HttpRequestMethodNotSupportedException("POST"));

        assertThat(appender.list).singleElement()
                .extracting(ILoggingEvent::getFormattedMessage)
                .isEqualTo("Client request POST /api/capabilities/***********/x rejected with 405 Method Not Allowed: HttpRequestMethodNotSupportedException");
    }

    @Test
    void lineBreaksInMessageIdAreReplaced() {
        resolve(request("POST", MESSAGE_PATTERN, "abc\r\nFAKE\u2028LINE\u0085X"), new MissingPrimaryDocumentException());

        assertThat(appender.list).singleElement()
                .extracting(ILoggingEvent::getFormattedMessage)
                .asString()
                .contains("for message [id=abc__FAKE_LINE_X]");
    }

    @Test
    void runsBeforeTheResolversOfSpringMvc() {
        // Spring MVC's own resolvers have order 0, and would otherwise answer e.g. invalid JSON before this one
        assertThat(resolver.getOrder()).isNegative();
    }

    private MockHttpServletResponse resolve(Exception ex) {
        return resolve(new MockHttpServletRequest(), ex);
    }

    private MockHttpServletResponse resolve(MockHttpServletRequest request, Exception ex) {
        request.setPreferredLocales(List.of(Locale.getDefault()));
        MockHttpServletResponse response = new MockHttpServletResponse();

        ModelAndView modelAndView = resolver.resolveException(request, response, null, ex);

        assertThat(modelAndView).isNotNull();
        return response;
    }

    private static MockHttpServletRequest request(String method, String pattern, String messageId) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, pattern != null && messageId != null
                ? pattern.replace("{messageId}", messageId)
                : pattern);
        if (pattern != null) {
            request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        }
        if (messageId != null) {
            request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("messageId", messageId));
        }
        return request;
    }

    private static ServiceRegistryUnavailableException serviceRegistryUnavailable() {
        return new ServiceRegistryUnavailableException("SR down", new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE));
    }
}
