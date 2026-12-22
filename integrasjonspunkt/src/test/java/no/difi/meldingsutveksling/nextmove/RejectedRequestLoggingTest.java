package no.difi.meldingsutveksling.nextmove;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import no.difi.meldingsutveksling.arkivmelding.ArkivmeldingUtil;
import no.difi.meldingsutveksling.clock.ClockConfig;
import no.difi.meldingsutveksling.config.IntegrasjonspunktHandlerExceptionResolver;
import no.difi.meldingsutveksling.config.JacksonConfig;
import no.difi.meldingsutveksling.config.MvcConfiguration;
import no.difi.meldingsutveksling.config.ValidationConfig;
import no.difi.meldingsutveksling.exceptions.MessageNotFoundException;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageOutController;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageService;
import no.difi.meldingsutveksling.nextmove.v2.OnBehalfOfNormalizer;
import no.difi.meldingsutveksling.oauth2.Oauth2ClientSecurityConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Checks that rejected requests are logged in the running Spring MVC setup, where Spring has resolvers of its own
 * that would otherwise answer some of the exceptions first.
 */
// The log appender is on a shared logger, and a Spring context starting in another test class resets Logback and
// removes it: so no other test class may run at the same time
@Isolated
@ContextConfiguration(classes = {
        Oauth2ClientSecurityConfig.class,
        ClockConfig.class,
        ValidationConfig.class,
        JacksonConfig.class,
        JacksonMockitoConfig.class,
        NextMoveMessageOutController.class,
        MvcConfiguration.class,
        IntegrasjonspunktHandlerExceptionResolver.class})
@WebMvcTest(NextMoveMessageOutController.class)
@ActiveProfiles("test")
class RejectedRequestLoggingTest {

    private static final String MESSAGE_ID = "0d1f2ac9-20b9-4d74-a35a-93a5a5903c7d";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private NextMoveMessageService messageService;
    @MockitoBean
    private OnBehalfOfNormalizer onBehalfOfNormalizer;
    @MockitoBean
    private ArkivmeldingUtil arkivmeldingUtil;

    private Logger logger;
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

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
    void invalidJsonIsLogged() throws Exception {
        mvc.perform(authenticated(post("/api/messages/out"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{ not json"))
                .andExpect(status().isBadRequest());

        assertThat(rejectedRequests()).containsExactly(
                "Client request POST /api/messages/out rejected with 400 Bad Request: HttpMessageNotReadableException");
    }

    @Test
    void invalidBusinessDocumentIsLogged() throws Exception {
        StandardBusinessDocument sbd = StandardBusinessDocumentTestData.getInputSbd(StandardBusinessDocumentTestData.ARKIVMELDING_MESSAGE_DATA);
        sbd.getStandardBusinessDocumentHeader().getDocumentIdentification().setStandard(null);

        mvc.perform(authenticated(post("/api/messages/out"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(sbd)))
                .andExpect(status().isBadRequest());

        assertThat(rejectedRequests()).containsExactly("Client request POST /api/messages/out rejected with 400 Bad Request:"
                + " MethodArgumentNotValidException: standardBusinessDocumentHeader.documentIdentification.standard must not be null");
    }

    @Test
    void exceptionFromTheIntegrasjonspunktIsLoggedWithTheMessageFromMessagesProperties() throws Exception {
        given(messageService.getMessage(MESSAGE_ID)).willThrow(new MessageNotFoundException(MESSAGE_ID));

        mvc.perform(authenticated(post("/api/messages/out/{messageId}", MESSAGE_ID)))
                .andExpect(status().isNotFound());

        assertThat(rejectedRequests()).containsExactly(
                "Client request POST /api/messages/out/{messageId} for message [id=%s] rejected with 404 Not Found: Message with messageId = %s was not found"
                        .formatted(MESSAGE_ID, MESSAGE_ID));
    }

    private static MockHttpServletRequestBuilder authenticated(MockHttpServletRequestBuilder request) {
        return request.with(SecurityMockMvcRequestPostProcessors.httpBasic("testuser", "testpassword"))
                .accept(MediaType.APPLICATION_JSON);
    }

    private java.util.List<String> rejectedRequests() {
        return appender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.startsWith("Client request"))
                .toList();
    }
}
