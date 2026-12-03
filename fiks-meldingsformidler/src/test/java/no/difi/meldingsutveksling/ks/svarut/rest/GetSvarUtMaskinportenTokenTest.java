package no.difi.meldingsutveksling.ks.svarut.rest;

import no.difi.meldingsutveksling.config.CacheConfig;
import no.difi.move.common.oauth.JwtTokenClient;
import no.difi.move.common.oauth.JwtTokenInput;
import no.difi.move.common.oauth.JwtTokenResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatcher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Tokenet caches med CacheConfig, slik som i applikasjonen. Hver consumer_org må få sitt eget token.
 */
class GetSvarUtMaskinportenTokenTest {

    private final JwtTokenClient jwtTokenClient = mock(JwtTokenClient.class);
    private AnnotationConfigApplicationContext context;
    private GetSvarUtMaskinportenToken getToken;

    @BeforeEach
    void setUp() {
        given(jwtTokenClient.fetchToken(argThat(consumerOrg(null)))).willReturn(new JwtTokenResponse().setAccessToken("egen"));
        given(jwtTokenClient.fetchToken(argThat(consumerOrg("991825827")))).willReturn(new JwtTokenResponse().setAccessToken("delegert-1"));
        given(jwtTokenClient.fetchToken(argThat(consumerOrg("974760673")))).willReturn(new JwtTokenResponse().setAccessToken("delegert-2"));

        context = new AnnotationConfigApplicationContext();
        context.register(CacheConfig.class);
        context.registerBean(GetSvarUtMaskinportenToken.class, () -> new GetSvarUtMaskinportenToken(jwtTokenClient));
        context.refresh();
        getToken = context.getBean(GetSvarUtMaskinportenToken.class);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void cachesTokenPerConsumerOrg() {
        assertThat(getToken.createMaskinportenToken(null)).isEqualTo("egen");
        assertThat(getToken.createMaskinportenToken("991825827")).isEqualTo("delegert-1");
        assertThat(getToken.createMaskinportenToken("974760673")).isEqualTo("delegert-2");
        assertThat(getToken.createMaskinportenToken(null)).isEqualTo("egen");
        assertThat(getToken.createMaskinportenToken("991825827")).isEqualTo("delegert-1");

        verify(jwtTokenClient, times(1)).fetchToken(argThat(consumerOrg(null)));
        verify(jwtTokenClient, times(1)).fetchToken(argThat(consumerOrg("991825827")));
        verify(jwtTokenClient, times(1)).fetchToken(argThat(consumerOrg("974760673")));
    }

    private static ArgumentMatcher<JwtTokenInput> consumerOrg(String consumerOrg) {
        return input -> input != null && Objects.equals(input.getConsumerOrg(), consumerOrg);
    }
}
