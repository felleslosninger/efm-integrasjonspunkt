package no.difi.meldingsutveksling.ks.svarut;

import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.config.CacheConfig;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import no.difi.meldingsutveksling.serviceregistry.ServiceRegistryLookup;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.ServiceRecord;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.move.common.io.pipe.PromiseMaker;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

/**
 * Cachen til {@link SvarUtService#getForsendelseId(Conversation)} med Spring-proxyen, slik den brukes av
 * statuspollingen.
 */
@SpringJUnitConfig
class SvarUtServiceCacheTest {

    private static final String MESSAGE_ID = "0b6bb8f1-5f3f-4d6b-9b0e-2b8a5d3c1e7a";

    @Configuration
    @EnableCaching
    static class Config {

        @Bean
        CacheManager cacheManager() {
            return new ConcurrentMapCacheManager(CacheConfig.CACHE_FORSENDELSEID);
        }

        @Bean
        SvarUtClient svarUtClient() {
            return mock(SvarUtClient.class);
        }

        @Bean
        ForsendelseIdRepository forsendelseIdRepository() {
            return mock(ForsendelseIdRepository.class);
        }

        @Bean
        @SuppressWarnings("unchecked")
        SvarUtService svarUtService(SvarUtClient svarUtClient, ForsendelseIdRepository forsendelseIdRepository) throws Exception {
            ServiceRegistryLookup serviceRegistryLookup = mock(ServiceRegistryLookup.class);
            String pem = new ClassPathResource("difi-cert-test.pem").getContentAsString(StandardCharsets.UTF_8);
            given(serviceRegistryLookup.getServiceRecord(any(), any()))
                .willReturn(new ServiceRecord(ServiceIdentifier.DPF, "910076787", pem, "http://localhost"));
            ObjectProvider<TransactionTemplate> noTransactions = mock(ObjectProvider.class);
            return new SvarUtService(svarUtClient, new PromiseMaker(Runnable::run, noTransactions), serviceRegistryLookup,
                forsendelseIdRepository);
        }
    }

    @Autowired
    private SvarUtService svarUtService;
    @Autowired
    private SvarUtClient svarUtClient;
    @Autowired
    private ForsendelseIdRepository forsendelseIdRepository;

    /**
     * En sending kan endre forsendelse-id-en, f.eks. når en annen levering av samme melding fra køen ble sendt først.
     * Statuspollingen skal da ikke fortsette å spørre etter den gamle id-en.
     */
    @Test
    void send_evictsCachedForsendelseId() {
        Conversation conversation = new Conversation();
        conversation.setMessageId(MESSAGE_ID);
        given(forsendelseIdRepository.findByMessageId(MESSAGE_ID)).willReturn(Optional.of(new ForsendelseIdEntry(MESSAGE_ID, "gammel-id")));
        assertThat(svarUtService.getForsendelseId(conversation)).isEqualTo("gammel-id");

        given(svarUtClient.sendMessage(eq(MESSAGE_ID), any(), any(), any())).willReturn("ny-id");
        svarUtService.send(message());

        given(forsendelseIdRepository.findByMessageId(MESSAGE_ID)).willReturn(Optional.of(new ForsendelseIdEntry(MESSAGE_ID, "ny-id")));
        assertThat(svarUtService.getForsendelseId(conversation)).isEqualTo("ny-id");
    }

    private static NextMoveOutMessage message() {
        NextMoveOutMessage message = mock(NextMoveOutMessage.class, Answers.RETURNS_DEEP_STUBS);
        given(message.getMessageId()).willReturn(MESSAGE_ID);
        given(message.getReceiverIdentifier()).willReturn("910076787");
        return message;
    }
}
