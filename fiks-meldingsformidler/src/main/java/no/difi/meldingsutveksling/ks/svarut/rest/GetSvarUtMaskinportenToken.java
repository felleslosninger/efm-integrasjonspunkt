package no.difi.meldingsutveksling.ks.svarut.rest;

import lombok.RequiredArgsConstructor;
import no.difi.move.common.oauth.JwtTokenClient;
import no.difi.move.common.oauth.JwtTokenInput;
import org.springframework.cache.annotation.Cacheable;

@RequiredArgsConstructor
class GetSvarUtMaskinportenToken {

    private final JwtTokenClient jwtTokenClient;

    /**
     * @param consumerOrg {@code null} for egen organisasjon. Er også nøkkelen i cachen, slik at hver organisasjon
     *                    får sitt eget token.
     */
    @Cacheable("svarUt.getMaskinportenToken")
    public String createMaskinportenToken(String consumerOrg) {
        JwtTokenInput input = new JwtTokenInput()
            .setConsumerOrg(consumerOrg);

        return jwtTokenClient.fetchToken(input).getAccessToken();
    }
}
