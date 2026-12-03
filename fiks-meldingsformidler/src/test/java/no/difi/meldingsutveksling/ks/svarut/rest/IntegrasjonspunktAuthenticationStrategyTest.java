package no.difi.meldingsutveksling.ks.svarut.rest;

import no.difi.meldingsutveksling.config.FiksConfig;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

class IntegrasjonspunktAuthenticationStrategyTest {

    private static final String OWN_ORGNR = "910075918";
    private static final String ON_BEHALF_OF = "991825827";

    private final GetSvarUtMaskinportenToken getToken = mock(GetSvarUtMaskinportenToken.class);
    private final HttpClient httpClient = new HttpClient();
    private ClientContext clientContext;
    private IntegrasjonspunktAuthenticationStrategy strategy;

    @BeforeEach
    void setUp() {
        FiksConfig.SvarUt.REST rest = new FiksConfig.SvarUt.REST()
            .setKontoId(UUID.randomUUID().toString())
            .setIntegrasjonId("integrasjon-id")
            .setIntegrasjonPassord("integrasjon-passord");
        rest.getPaaVegneAv().put(ON_BEHALF_OF, new FiksConfig.SvarUt.RestPaaVegneAv()
            .setKontoId(UUID.randomUUID().toString())
            .setIntegrasjonId("annen-integrasjon-id")
            .setIntegrasjonPassord("annet-integrasjon-passord"));
        clientContext = new ClientContext(new SvarUtRestAccounts(OWN_ORGNR, rest));
        strategy = new IntegrasjonspunktAuthenticationStrategy(clientContext, getToken);
        given(getToken.createMaskinportenToken(null)).willReturn("egen");
        given(getToken.createMaskinportenToken(ON_BEHALF_OF)).willReturn("delegert");
    }

    @AfterEach
    void tearDown() throws Exception {
        httpClient.stop();
    }

    @Test
    void headersSetOnAnotherThread_useTheSenderFromTheCallingThread() {
        Request request = clientContext.withSenderOrg(ON_BEHALF_OF, account -> strategy.attachAuthentication(newRequest()));

        // Som Jetty sitt onRequestBegin, på en annen tråd der ClientContext ikke har avsenderen
        CompletableFuture.runAsync(() -> strategy.setAuthenticationHeaders(request)).join();

        assertThat(request.getHeaders().get("Authorization")).isEqualTo("Bearer delegert");
        assertThat(request.getHeaders().get("IntegrasjonId")).isEqualTo("annen-integrasjon-id");
        assertThat(request.getHeaders().get("IntegrasjonPassord")).isEqualTo("annet-integrasjon-passord");
    }

    @Test
    void ownOrganization_usesTokenWithoutConsumerOrg() {
        Request request = clientContext.withSenderOrg(OWN_ORGNR, account -> strategy.attachAuthentication(newRequest()));
        strategy.setAuthenticationHeaders(request);

        assertThat(request.getHeaders().get("Authorization")).isEqualTo("Bearer egen");
        assertThat(request.getHeaders().get("IntegrasjonId")).isEqualTo("integrasjon-id");
    }

    @Test
    void outsideWithSenderOrg_fails() {
        assertThatExceptionOfType(IllegalStateException.class)
            .isThrownBy(() -> strategy.attachAuthentication(newRequest()));
    }

    @Test
    void tokenFailure_isThrownToTheCaller() {
        given(getToken.createMaskinportenToken(ON_BEHALF_OF)).willThrow(new IllegalStateException("not delegated"));

        assertThatExceptionOfType(IllegalStateException.class)
            .isThrownBy(() -> clientContext.withSenderOrg(ON_BEHALF_OF, account -> strategy.attachAuthentication(newRequest())))
            .withMessage("not delegated");
    }

    @Test
    void requestWithoutAttachedAuthentication_isNotAuthenticatedAsOwnOrganization() {
        Request request = newRequest();

        clientContext.withSenderOrg(ON_BEHALF_OF, account -> {
            strategy.setAuthenticationHeaders(request);
            return null;
        });

        assertThat(request.getHeaders().get("Authorization")).isNull();
        assertThat(request.getHeaders().get("IntegrasjonId")).isNull();
    }

    private Request newRequest() {
        return httpClient.newRequest("http://localhost/api/v2/forsendelsestyper");
    }
}
