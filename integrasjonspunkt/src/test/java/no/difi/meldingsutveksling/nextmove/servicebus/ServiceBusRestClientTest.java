package no.difi.meldingsutveksling.nextmove.servicebus;

import no.difi.meldingsutveksling.api.NextMoveQueue;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Optional;

import static no.difi.meldingsutveksling.ServiceIdentifier.DPE;
import static no.difi.meldingsutveksling.config.CacheConfig.CACHE_GET_SAS_KEY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withUnauthorizedRequest;

@ExtendWith(MockitoExtension.class)
class ServiceBusRestClientTest {

    private static final String QUEUE_URL = "http://servicebus.example/nextbestqueue123456789innsyn";
    private static final String HEAD_URL = QUEUE_URL + "/messages/head";
    private static final String SERVICE_BUS_ERROR = "<Error><Code>500</Code><Detail>Error during communication with " +
            "Service Bus. Check the connection information, then retry.</Detail></Error>";

    @Mock
    private ServiceBusPayloadConverter payloadConverter;
    @Mock
    private NextMoveQueue nextMoveQueue;
    @Mock
    private ServiceBusUtil serviceBusUtil;
    @Mock
    private CacheManager cacheManager;

    private MockRestServiceServer server;
    private ServiceBusRestClient client;

    @BeforeEach
    void setUp() {
        IntegrasjonspunktProperties.ServiceBus serviceBus = new IntegrasjonspunktProperties.ServiceBus();
        serviceBus.setBaseUrl("servicebus.example");
        serviceBus.setUseHttps(false);
        serviceBus.setSasKeyName("keyname");
        serviceBus.setReadMaxMessages(50);
        serviceBus.setConnectTimeout(1000);
        IntegrasjonspunktProperties.NextMove nextMove = new IntegrasjonspunktProperties.NextMove();
        nextMove.setServiceBus(serviceBus);
        IntegrasjonspunktProperties props = new IntegrasjonspunktProperties();
        props.setNextmove(nextMove);

        when(serviceBusUtil.getLocalQueuePath()).thenReturn("nextbestqueue123456789innsyn");
        when(serviceBusUtil.getSasKey()).thenReturn("saskey");

        ServiceBusRestTemplate restTemplate = new ServiceBusRestTemplate(props, new ServiceBusRestErrorHandler(cacheManager));
        server = MockRestServiceServer.bindTo(restTemplate).build();
        client = new ServiceBusRestClient(props, JsonMapper.builder().build(), payloadConverter, nextMoveQueue,
                serviceBusUtil, restTemplate);
    }

    @Test
    void receiveMessage_serverError_returnsEmpty() {
        server.expect(requestTo(HEAD_URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body(SERVICE_BUS_ERROR));

        Optional<ServiceBusMessage> message = client.receiveMessage();

        assertThat(message).isEmpty();
        server.verify();
    }

    @Test
    void getAllMessagesRest_serverErrorOnFirstReceive_doesNotThrow() {
        server.expect(requestTo(HEAD_URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body(SERVICE_BUS_ERROR));

        assertDoesNotThrow(() -> client.getAllMessagesRest());

        server.verify();
        verifyNoInteractions(nextMoveQueue);
    }

    @Test
    void getAllMessagesRest_serverErrorAfterReceivingMessage_receivedMessageIsEnqueuedAndDeleted() {
        StandardBusinessDocument sbd = givenMessageOnQueue("m1", "lock1");
        server.expect(requestTo(HEAD_URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body(SERVICE_BUS_ERROR));
        server.expect(requestTo(QUEUE_URL + "/messages/m1/lock1")).andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess());

        assertDoesNotThrow(() -> client.getAllMessagesRest());

        server.verify();
        verify(nextMoveQueue).enqueueIncomingMessage(eq(sbd), eq(DPE), isNull());
    }

    @Test
    void getAllMessagesRest_deleteFails_remainingMessagesAreEnqueuedAndDeleted() {
        StandardBusinessDocument sbd1 = givenMessageOnQueue("m1", "lock1");
        StandardBusinessDocument sbd2 = givenMessageOnQueue("m2", "lock2");
        server.expect(requestTo(HEAD_URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        server.expect(requestTo(QUEUE_URL + "/messages/m1/lock1")).andExpect(method(HttpMethod.DELETE))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body(SERVICE_BUS_ERROR));
        server.expect(requestTo(QUEUE_URL + "/messages/m2/lock2")).andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess());

        assertDoesNotThrow(() -> client.getAllMessagesRest());

        server.verify();
        verify(nextMoveQueue).enqueueIncomingMessage(eq(sbd1), eq(DPE), isNull());
        verify(nextMoveQueue).enqueueIncomingMessage(eq(sbd2), eq(DPE), isNull());
    }

    @Test
    void receiveMessage_connectionError_returnsEmpty() {
        server.expect(requestTo(HEAD_URL)).andExpect(method(HttpMethod.POST))
                .andRespond(request -> {
                    throw new IOException("Read timed out");
                });

        assertThat(client.receiveMessage()).isEmpty();
        server.verify();
    }

    @Test
    void receiveMessage_clientError_returnsEmpty() {
        server.expect(requestTo(HEAD_URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(client.receiveMessage()).isEmpty();
        server.verify();
    }

    @Test
    void getAllMessagesRest_deleteFailsWithConnectionErrorOrLostLock_remainingMessagesAreEnqueuedAndDeleted() {
        StandardBusinessDocument sbd1 = givenMessageOnQueue("m1", "lock1");
        StandardBusinessDocument sbd2 = givenMessageOnQueue("m2", "lock2");
        StandardBusinessDocument sbd3 = givenMessageOnQueue("m3", "lock3");
        server.expect(requestTo(HEAD_URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.NO_CONTENT));
        server.expect(requestTo(QUEUE_URL + "/messages/m1/lock1")).andExpect(method(HttpMethod.DELETE))
                .andRespond(request -> {
                    throw new IOException("Connection reset");
                });
        server.expect(requestTo(QUEUE_URL + "/messages/m2/lock2")).andExpect(method(HttpMethod.DELETE))
                .andRespond(withStatus(HttpStatus.GONE));
        server.expect(requestTo(QUEUE_URL + "/messages/m3/lock3")).andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess());

        assertDoesNotThrow(() -> client.getAllMessagesRest());

        server.verify();
        verify(nextMoveQueue).enqueueIncomingMessage(eq(sbd1), eq(DPE), isNull());
        verify(nextMoveQueue).enqueueIncomingMessage(eq(sbd2), eq(DPE), isNull());
        verify(nextMoveQueue).enqueueIncomingMessage(eq(sbd3), eq(DPE), isNull());
    }

    @Test
    void getAllMessagesRest_unauthorized_clearsSasKeyCacheAndDoesNotThrow() {
        Cache cache = mock(Cache.class);
        when(cacheManager.getCache(CACHE_GET_SAS_KEY)).thenReturn(cache);
        server.expect(requestTo(HEAD_URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withUnauthorizedRequest());

        assertDoesNotThrow(() -> client.getAllMessagesRest());

        server.verify();
        verify(cache).clear();
        verify(nextMoveQueue, never()).enqueueIncomingMessage(any(), any(), any());
    }

    private StandardBusinessDocument givenMessageOnQueue(String messageId, String lockToken) {
        StandardBusinessDocument sbd = mock(StandardBusinessDocument.class);
        String body = "payload-" + messageId;
        when(payloadConverter.convert(body)).thenReturn(ServiceBusPayload.of(sbd, null));

        HttpHeaders headers = new HttpHeaders();
        headers.add("BrokerProperties",
                "{\"MessageId\":\"%s\",\"LockToken\":\"%s\",\"SequenceNumber\":\"1\"}".formatted(messageId, lockToken));
        ResponseCreator response = withStatus(HttpStatus.CREATED).headers(headers)
                .contentType(MediaType.TEXT_PLAIN).body(body);
        server.expect(requestTo(HEAD_URL)).andExpect(method(HttpMethod.POST)).andRespond(response);
        return sbd;
    }
}
