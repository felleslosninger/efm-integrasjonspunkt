package no.difi.meldingsutveksling.ks.svarut.rest;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.ks.svarut.klient.AuthenticationStrategy;
import org.eclipse.jetty.client.Request;
import org.jspecify.annotations.NonNull;

/**
 * fiks-svarut-klient kaller {@link #setAuthenticationHeaders} fra {@code onRequestBegin}, som Jetty kan kjøre på en
 * annen tråd enn den som gjør kallet, og der Jetty bare logger unntak. Kontoen fra {@link ClientContext} og
 * Maskinporten-tokenet hentes derfor i {@link #attachAuthentication}, som brukes som {@code requestInterceptor} og
 * kjøres på tråden som lager requesten. Feiler token-hentingen (f.eks. fordi organisasjonen ikke har delegert
 * ks:fiks i Altinn), feiler dermed kallet med den feilen.
 */
@Slf4j
@RequiredArgsConstructor
class IntegrasjonspunktAuthenticationStrategy implements AuthenticationStrategy {

    private static final String AUTHENTICATION_ATTRIBUTE = Authentication.class.getName();

    private final ClientContext clientContext;
    private final GetSvarUtMaskinportenToken getSvarUtMaskinportenToken;

    Request attachAuthentication(Request request) {
        SvarUtRestAccount account = clientContext.getAccount();
        String token = getSvarUtMaskinportenToken.createMaskinportenToken(account.consumerOrg());
        return request.attribute(AUTHENTICATION_ATTRIBUTE, new Authentication(account, token));
    }

    @Override
    public void setAuthenticationHeaders(@NonNull Request request) {
        if (!(request.getAttributes().get(AUTHENTICATION_ATTRIBUTE) instanceof Authentication(SvarUtRestAccount account, String token))) {
            // Skal ikke skje: alle klientene er satt opp med attachAuthentication. Sender heller uten autentisering
            // enn med feil organisasjon.
            log.error("No SvarUt authentication on request to {}, sending it without authentication", request.getURI());
            return;
        }
        request.headers(headers ->
            headers
                .add("Authorization", "Bearer " + token)
                .add("IntegrasjonId", account.integrasjonId())
                .add("IntegrasjonPassord", account.integrasjonPassord())
        );
    }

    private record Authentication(SvarUtRestAccount account, String token) {

        @Override
        public String toString() {
            return "Authentication[account=%s]".formatted(account);
        }
    }
}
