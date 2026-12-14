package no.difi.meldingsutveksling.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import no.difi.meldingsutveksling.config.DigitalPostInnbyggerConfig;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.reactive.function.client.WebClientRequestException;

import java.net.SocketException;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class DpiStatusPollingTest {

    private final DpiReceiptService dpiReceiptService = mock(DpiReceiptService.class);
    private final ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    private final ListAppender<ILoggingEvent> logAppender = new ListAppender<>();
    private Logger logger;
    private Level previousLogLevel;
    private DpiStatusPolling dpiStatusPolling;

    @BeforeEach
    void setUp() {
        // Test classes run concurrently, and SLF4J hands out a SubstituteLogger while another thread initializes it
        logger = (Logger) await().atMost(Duration.ofSeconds(10))
                .until(() -> LoggerFactory.getLogger(DpiStatusPolling.class), Logger.class::isInstance);
        previousLogLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        logAppender.start();
        logger.addAppender(logAppender);

        executor.setCorePoolSize(2);
        executor.initialize();

        IntegrasjonspunktProperties properties = new IntegrasjonspunktProperties();
        IntegrasjonspunktProperties.FeatureToggle feature = new IntegrasjonspunktProperties.FeatureToggle();
        feature.setEnableReceipts(true);
        feature.setEnableDPI(true);
        properties.setFeature(feature);
        DigitalPostInnbyggerConfig dpi = new DigitalPostInnbyggerConfig();
        dpi.setMpcId("mpc");
        dpi.setMpcConcurrency(2);
        properties.setDpi(dpi);

        dpiStatusPolling = new DpiStatusPolling(properties, executor, dpiReceiptService);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(logAppender);
        logger.setLevel(previousLogLevel);
        executor.shutdown();
    }

    @Test
    void transientFailureIsLoggedAsWarningWithoutStackTrace() {
        doThrow(new WebClientRequestException(new SocketException("Connection reset"), HttpMethod.GET,
                URI.create("https://c2.example/messages/in"), new HttpHeaders()))
                .when(dpiReceiptService).handleReceipts("mpc-0");

        dpiStatusPolling.dpiReceiptsScheduledTask();

        assertThat(logAppender.list)
                .filteredOn(event -> event.getLevel() == Level.WARN)
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getFormattedMessage())
                            .startsWith("Polling of DPI receipts for mpcId=mpc-0 failed, will retry at next polling: ")
                            .contains("Connection reset");
                    assertThat(event.getThrowableProxy()).isNull();
                });
        assertThat(logAppender.list)
                .filteredOn(event -> event.getLevel() == Level.DEBUG && event.getThrowableProxy() != null)
                .hasSize(1);
        assertThat(logAppender.list).noneMatch(event -> event.getLevel() == Level.ERROR);
        verify(dpiReceiptService).handleReceipts("mpc-1");
    }

    @Test
    void otherFailureIsLoggedAsErrorWithStackTrace() {
        doThrow(new IllegalStateException("Unexpected")).when(dpiReceiptService).handleReceipts("mpc-0");

        dpiStatusPolling.dpiReceiptsScheduledTask();

        assertThat(logAppender.list)
                .filteredOn(event -> event.getLevel() == Level.ERROR)
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getFormattedMessage()).isEqualTo("Polling of DPI receipts for mpcId=mpc-0 failed");
                    assertThat(event.getThrowableProxy().getClassName()).isEqualTo(IllegalStateException.class.getName());
                });
        assertThat(logAppender.list).noneMatch(event -> event.getLevel() == Level.WARN);
    }

    @Test
    void waitsForAllMpcsWhenOneFails() {
        // Otherwise the schedule could fire again while an MPC is still being polled, and consume it concurrently
        AtomicBoolean slowMpcCompleted = new AtomicBoolean();
        doThrow(new IllegalStateException("Unexpected")).when(dpiReceiptService).handleReceipts("mpc-0");
        doAnswer(invocation -> {
            Thread.sleep(300);
            slowMpcCompleted.set(true);
            return null;
        }).when(dpiReceiptService).handleReceipts("mpc-1");

        dpiStatusPolling.dpiReceiptsScheduledTask();

        assertThat(slowMpcCompleted).isTrue();
    }

    @Test
    void returnsQuietlyWhenInterrupted() {
        // E.g. when the application shuts down
        Thread.currentThread().interrupt();

        dpiStatusPolling.dpiReceiptsScheduledTask();

        assertThat(Thread.interrupted()).as("interrupt flag is restored").isTrue();
        assertThat(logAppender.list).noneMatch(event -> event.getLevel() == Level.ERROR);
    }
}
