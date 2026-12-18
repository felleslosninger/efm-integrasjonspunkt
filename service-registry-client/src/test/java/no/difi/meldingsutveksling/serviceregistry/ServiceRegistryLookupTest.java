package no.difi.meldingsutveksling.serviceregistry;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.json.JsonMapper;
import com.nimbusds.jose.proc.BadJWSException;
import lombok.SneakyThrows;
import no.difi.meldingsutveksling.config.CacheConfig;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.MeldingsUtvekslingRuntimeException;
import no.difi.meldingsutveksling.serviceregistry.client.ServiceRegistryRestClient;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.EntityType;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.IdentifierResource;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.InfoRecord;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.ServiceRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static no.difi.meldingsutveksling.ServiceIdentifier.DPO;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.core.Is.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

@SpringJUnitConfig(classes = ServiceRegistryLookupTest.Config.class)
public class ServiceRegistryLookupTest {

    private static final String ORGNR = "12345678";
    private static final String ORGNR2 = "23456789";
    private static final String ORGNAME = "test";
    private static final String DEFAULT_PROCESS = "urn:no:difi:profile:arkivmelding:administrasjon:ver1.0";
    private static final String DEFAULT_DOCTYPE = "urn:no:difi:arkivmelding:xsd::arkivmelding";

    @Configuration
    @EnableCaching
    @Import({ServiceRegistryClient.class, ServiceRegistryLookup.class})
    static class Config {

        // Simulating your caching configuration
        @Bean
        CacheManager cacheManager() {
            return new ConcurrentMapCacheManager();
        }

        @Bean
        ObjectMapper objectMapper() {
            return JsonMapper.builder()
                .enable(EnumFeature.READ_UNKNOWN_ENUM_VALUES_USING_DEFAULT_VALUE)
                .build();
        }
    }

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private ServiceRegistryLookup service;

    @Autowired
    private ServiceRegistryClient serviceRegistryClient;

    @MockitoBean
    private IntegrasjonspunktProperties properties;

    @MockitoBean
    private SasKeyRepository sasKeyRepoMock;

    @MockitoBean
    private ServiceRegistryRestClient client;

    private final ServiceRecord dpo = new ServiceRecord(DPO, "000", "certificate", "http://localhost:4567");

    @BeforeEach
    public void setup() {
        IntegrasjonspunktProperties.Arkivmelding arkivmeldingProps = new IntegrasjonspunktProperties.Arkivmelding().setDefaultProcess("foo");
        when(properties.getArkivmelding()).thenReturn(arkivmeldingProps);
        IntegrasjonspunktProperties.Arkivmelding arkivmelding = mock(IntegrasjonspunktProperties.Arkivmelding.class);
        IntegrasjonspunktProperties.FeatureToggle feature = mock(IntegrasjonspunktProperties.FeatureToggle.class);
        when(arkivmelding.getDefaultProcess()).thenReturn(DEFAULT_PROCESS);
        when(properties.getArkivmelding()).thenReturn(arkivmelding);
        when(properties.getFeature()).thenReturn(feature);
        when(properties.getFeature().isEnableDsfPrintLookup()).thenReturn(true);
        dpo.setProcess(DEFAULT_PROCESS);
        dpo.setDocumentTypes(Collections.singletonList(DEFAULT_DOCTYPE));
    }

    @AfterEach
    public void after() {
        cacheManager.getCacheNames().forEach(p -> Objects.requireNonNull(cacheManager.getCache(p)).clear());
    }

    @SneakyThrows
    @Test
    public void organizationWithoutServiceRecord() {
        final String json = new SRContentBuilder().build();
        when(client.getResource(eq("identifier/{identifier}"), anyMap())).thenReturn(json);

        assertThrows(ServiceRegistryLookupException.class, () -> this.service.getServiceRecord(SRParameter.builder(ORGNR).build()));
    }

    @Test
    public void noEntityForOrganization() throws BadJWSException {
        when(client.getResource(eq("identifier/{identifier}"), anyMap())).thenThrow(new HttpClientErrorException(HttpStatus.NOT_FOUND));

        assertThrows(ServiceRegistryLookupException.class, () -> this.service.getServiceRecord(SRParameter.builder(ORGNR).build()));
    }

    @Test
    public void serviceRecordsLookupWithInvalidIdentifier() throws BadJWSException {
        byte[] body = "{\"error_code\":\"\",\"error_description\":\"Invalid value for 'identifier'\"}".getBytes(StandardCharsets.UTF_8);
        when(client.getResource(eq("identifier/{identifier}"), anyMap()))
                .thenThrow(HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "Bad Request", HttpHeaders.EMPTY, body, StandardCharsets.UTF_8));

        List<ILoggingEvent> events = warningsAndErrorsLoggedDuring(() -> {
            MeldingsUtvekslingRuntimeException e = assertThrows(MeldingsUtvekslingRuntimeException.class,
                    () -> this.service.getServiceRecords(SRParameter.builder("1234").build()));
            ServiceRegistryBadRequestException cause = assertInstanceOf(ServiceRegistryBadRequestException.class, e.getCause());
            assertThat(cause.getErrorDescription(), is("Invalid value for 'identifier'"));
        });

        assertSingleWarningWithoutStacktrace(events, "Invalid value for 'identifier'");
    }

    @Test
    public void serviceRecordsLookupWithInvalidIdentifierAndUnparsableErrorResponse() throws BadJWSException {
        when(client.getResource(eq("identifier/{identifier}"), anyMap()))
                .thenThrow(HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "Bad Request", HttpHeaders.EMPTY, "not json".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));

        List<ILoggingEvent> events = warningsAndErrorsLoggedDuring(() -> {
            MeldingsUtvekslingRuntimeException e = assertThrows(MeldingsUtvekslingRuntimeException.class,
                    () -> this.service.getServiceRecords(SRParameter.builder("1234").build()));
            ServiceRegistryBadRequestException cause = assertInstanceOf(ServiceRegistryBadRequestException.class, e.getCause());
            assertThat(cause.getErrorDescription(), is("Bad Request"));
        });

        // The parse failure is logged at DEBUG only, so the WARN about the rejected lookup is the only line
        assertSingleWarningWithoutStacktrace(events, "Bad Request");
    }

    @Test
    public void serviceRecordsLookupWithInvalidIdentifierAndNoErrorDescription() throws BadJWSException {
        when(client.getResource(eq("identifier/{identifier}"), anyMap()))
                .thenThrow(HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "Bad Request", HttpHeaders.EMPTY, "{}".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));

        MeldingsUtvekslingRuntimeException e = assertThrows(MeldingsUtvekslingRuntimeException.class,
                () -> this.service.getServiceRecords(SRParameter.builder("1234").build()));
        ServiceRegistryBadRequestException cause = assertInstanceOf(ServiceRegistryBadRequestException.class, e.getCause());
        assertThat(cause.getErrorDescription(), is("Bad Request"));
    }

    @Test
    public void serviceRecordsLookupRejectedWithOtherClientErrorIsNotBadRequest() throws BadJWSException {
        when(client.getResource(eq("identifier/{identifier}"), anyMap()))
                .thenThrow(HttpClientErrorException.create(HttpStatus.FORBIDDEN, "Forbidden", HttpHeaders.EMPTY, null, null));

        MeldingsUtvekslingRuntimeException e = assertThrows(MeldingsUtvekslingRuntimeException.class,
                () -> this.service.getServiceRecords(SRParameter.builder(ORGNR).build()));
        assertInstanceOf(ServiceRegistryLookupException.class, e.getCause());
        assertThat(e.getCause() instanceof ServiceRegistryBadRequestException, is(false));
    }

    /**
     * Reads the log events from Logback, keeping only WARN and ERROR events from this thread, so that tests running
     * concurrently cannot add events.
     */
    private static List<ILoggingEvent> warningsAndErrorsLoggedDuring(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger("no.difi.meldingsutveksling.serviceregistry");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        String thread = Thread.currentThread().getName();
        return appender.list.stream()
                .filter(event -> thread.equals(event.getThreadName()))
                .filter(event -> event.getLevel().isGreaterOrEqual(Level.WARN))
                .toList();
    }

    private static void assertSingleWarningWithoutStacktrace(List<ILoggingEvent> events, String expectedDescription) {
        assertEquals(1, events.size(), events::toString);
        ILoggingEvent event = events.getFirst();
        assertEquals(Level.WARN, event.getLevel());
        assertNull(event.getThrowableProxy(), "Expected no stacktrace");
        assertTrue(event.getFormattedMessage().endsWith(": " + expectedDescription), event.getFormattedMessage());
    }

    @ParameterizedTest
    @EnumSource(value = HttpStatus.class, names = {"BAD_GATEWAY", "SERVICE_UNAVAILABLE", "GATEWAY_TIMEOUT"})
    public void serviceRecordLookupWhenServiceRegistryIsTemporarilyUnavailable(HttpStatus status) throws BadJWSException {
        when(client.getResource(anyString(), anyMap())).thenThrow(HttpServerErrorException.create(status, status.getReasonPhrase(), HttpHeaders.EMPTY, null, null));

        assertThrows(ServiceRegistryUnavailableException.class, () -> this.service.getServiceRecord(SRParameter.builder(ORGNR).build()));
        assertThrows(ServiceRegistryUnavailableException.class, () -> this.service.getServiceRecord(SRParameter.builder(ORGNR).process(DEFAULT_PROCESS).build(), DEFAULT_DOCTYPE));
        assertThrows(ServiceRegistryUnavailableException.class, () -> this.service.getServiceRecords(SRParameter.builder(ORGNR).build()));
        assertThrows(ServiceRegistryUnavailableException.class, () -> this.service.getInfoRecord(ORGNR));
    }

    @Test
    public void serviceRecordLookupWhenServiceRegistryFailsWithInternalServerError() throws BadJWSException {
        when(client.getResource(eq("identifier/{identifier}"), anyMap())).thenThrow(new HttpServerErrorException(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThrows(HttpServerErrorException.class, () -> this.service.getServiceRecord(SRParameter.builder(ORGNR).build()));
    }

    @Test
    public void certificateLookupWhenServiceRegistryIsTemporarilyUnavailable() throws BadJWSException {
        when(client.getResource(eq("virksert/{identifier}"), anyMap())).thenThrow(new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE));

        assertThrows(ServiceRegistryUnavailableException.class, () -> serviceRegistryClient.getCertificate(ORGNR));
    }

    @Test
    public void organizationWithSingleServiceRecordHasServiceRecord() throws BadJWSException, ServiceRegistryLookupException {
        final String json = new SRContentBuilder().withServiceRecord(dpo).build();
        when(client.getResource(eq("identifier/{identifier}"), anyMap())).thenReturn(json);

        final ServiceRecord serviceRecord = service.getServiceRecord(SRParameter.builder(ORGNR).build());

        assertThat(serviceRecord, is(dpo));
    }

    @Test
    public void testThatConversationIdIsNotInCacheKey() throws BadJWSException, ServiceRegistryLookupException {
        final String json = new SRContentBuilder().withServiceRecord(dpo).build();
        when(client.getResource(any(), anyMap())).thenReturn(json);

        String conversationId1 = UUID.randomUUID().toString();
        String conversationId2 = UUID.randomUUID().toString();
        service.getServiceRecord(SRParameter.builder(ORGNR).conversationId(conversationId1).build());
        service.getServiceRecord(SRParameter.builder(ORGNR).conversationId(conversationId1).build());
        service.getServiceRecord(SRParameter.builder(ORGNR).conversationId(conversationId2).build());
        service.getServiceRecord(SRParameter.builder(ORGNR).build());
        service.getServiceRecord(SRParameter.builder(ORGNR2).build());

        verify(client, times(2)).getResource(anyString(), anyMap());
    }

    @Test
    public void testSasKeyCacheInvalidation() throws BadJWSException {
        when(client.getResource(eq("sastoken"))).thenReturn("123").thenReturn("456");

        assertThat(service.getSasKey(), is("123"));
        Objects.requireNonNull(cacheManager.getCache(CacheConfig.CACHE_GET_SAS_KEY)).clear();
        assertThat(service.getSasKey(), is("456"));
    }

    @Test
    public void getInfoRecordWhenUnknownServiceIdentifierFromServiceRegistry() throws BadJWSException {
        when(client.getResource(any(), anyMap())).thenReturn("""
            {
              "infoRecord": {
                "identifier": "910077473",
                "organizationName": "TEST - C4",
                "postadresse": null,
                "entityType": {
                  "name": "ORGL"
                }
              },
              "serviceRecords": [
                {
                  "organisationNumber": "910077473",
                  "pemCertificate": "-----BEGIN CERTIFICATE-----\\nMIICujCCAaKgAwIBAgIEXIe4TjANBgkqhkiG9w0BAQsFADAeMRwwGgYDVQQDDBNE\\nSUZJIHRlc3QgOTEwMDc1OTE4MCAXDTE5MDMxMjEzNDY1NFoYDzIxMTkwMzEyMTM0\\nNjU0WjAeMRwwGgYDVQQDDBNESUZJIHRlc3QgOTEwMDc1OTE4MIIBIjANBgkqhkiG\\n9w0BAQEFAAOCAQ8AMIIBCgKCAQEArdbwXXtDgA3SJiNlYoG1F65zzOMqxJyd4Rvl\\n8ofMP7gVfze9E2ydRg05m/dzQPIRhOPPlzsYwBBtkIH+iy+lJ6lh+l62SLXLhUCF\\n4Z36uxbIIw8C/w0VMuiuoYwMig7AKX+hwqa2qCmL45b9eRMXkMMrZuWQvloXCONQ\\nyCrQ5uNkZ/sGCiHqPekobjQ4AU0m/W0O2+NbyBsddZQ88BnBhEZyMj7K8xul0pM0\\nT5JkGybfKVBYooyHFeWfJTZ+z8sae8cB4b6XJtjil3MPfOgIU1W2cj8hkY7DyGfI\\n7pjwAKNL45S2F0v2jaI37a5p4x5BzSvmDksh2pmevkwGBHRkMQIDAQABMA0GCSqG\\nSIb3DQEBCwUAA4IBAQAKZACSKEWNvcVzKuP/e17w/abzLRB4iIrFktb1wlJV4Zab\\n5LP8spP6yfpTRSnle7P+K145dSSYCnsutFe7aZ0wOSLKQLOUWCmZFHSXlSYymss1\\nx3aRk8Cg3itMuRwrViugHpWpJq+TRMq863W7sPgGLLAoGBIdWa9swI9JdazGD7/o\\nyUTK1+GOI2yciDQaFiH+HlP9auGCs8X0HlZizYtJqivbSyGM9nH0Z0/T5asTHFig\\nARLdWrnH1oKfEfE3sN/whPXoZtHyD/39u+Sk/FIzjnNEIrSHgpkSN6lY3DfjYH+k\\nF/OZ/A6+cmGBmH7aMO7GIVR2NZgUeVj7Bu1W7WkP\\n-----END CERTIFICATE-----",
                  "process": "urn:no:difi:profile:arkivmelding:administrasjon:ver1.0",
                  "documentTypes": [
                    "urn:no:difi:arkivmelding:xsd::arkivmelding"
                  ],
                  "service": {
                    "identifier": "STRANGE",
                    "endpointUrl": "http://localhost:9800",
                    "serviceCode": "4192",
                    "serviceEditionCode": "270815"
                  }
                }
              ]
            }
            """);

        assertNotNull(service.getInfoRecord(ORGNR));
    }


    public static class SRContentBuilder {
        private ServiceRecord serviceRecord;

        SRContentBuilder withServiceRecord(ServiceRecord serviceRecord) {
            this.serviceRecord = serviceRecord;
            return this;
        }

        String build() {
            EntityType entityType = new EntityType("Organisasjonsledd", "ORGL");
            InfoRecord infoRecord = new InfoRecord(ORGNR, ORGNAME, entityType);

            IdentifierResource resource = new IdentifierResource()
                .setInfoRecord(infoRecord)
                .setServiceRecords(serviceRecord == null ? Collections.emptyList() : Collections.singletonList(this.serviceRecord));

            try {
                return new JsonMapper().writeValueAsString(resource);
            } catch (JacksonException e) {
                throw new RuntimeException(e);
            }
        }
    }

}
