package no.difi.meldingsutveksling.ks.svarut;

import lombok.RequiredArgsConstructor;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.nextmove.NextMoveRuntimeException;

import jakarta.annotation.PostConstruct;

import java.util.Map;
import java.util.regex.Pattern;

import static com.google.common.base.Strings.isNullOrEmpty;

@RequiredArgsConstructor
public class SvarUtConnectionCheck {

    // Not part of a longer number, such as an organization number in the error message
    private static final Pattern UNAUTHORIZED = Pattern.compile("(?<!\\d)401(?!\\d)");

    private final SvarUtService svarUtService;
    private final IntegrasjonspunktProperties properties;

    @PostConstruct
    public void checkTheConnection() {
        boolean rest = properties.getFiks().getUt().usesRest();
        if (rest || !isNullOrEmpty(properties.getFiks().getUt().getUsername())) {
            check(properties.getOrg().getNumber(), rest, false);
        }

        Map<String, ?> paaVegneAv = rest
            ? properties.getFiks().getUt().getRest().getPaaVegneAv()
            : properties.getFiks().getUt().getPaaVegneAv();
        paaVegneAv.keySet().forEach(orgnr -> check(orgnr, rest, true));
    }

    private void check(String orgnr, boolean rest, boolean paaVegneAv) {
        try {
            svarUtService.retreiveForsendelseTyper(orgnr);
        } catch (Exception e) {
            String message = "SvarUt connection check failed for orgnr %s. Couldn't retrieve forsendelse typer from SvarUt.".formatted(orgnr);
            if (rest && paaVegneAv) {
                // The forsendelse typer are not per konto, so a wrong kontoid is not detected here
                message += " Sending on behalf of %1$s uses a Maskinporten token with consumer_org=%1$s, which requires %1$s to have delegated the Maskinporten scopes (difi.move.fiks.ut.rest.maskinporten.scopes) to you in Altinn.".formatted(orgnr);
            }
            String errorMessage = e.getMessage();
            if (errorMessage != null && UNAUTHORIZED.matcher(errorMessage).find()) {
                String integration = paaVegneAv
                    ? "difi.move.fiks.ut.rest.paa-vegne-av.%1$s.integrasjon-id/integrasjon-passord (or difi.move.fiks.ut.rest.integrasjon-id/integrasjon-passord if they are not set)".formatted(orgnr)
                    : "difi.move.fiks.ut.rest.integrasjon-id, difi.move.fiks.ut.rest.integrasjon-passord";
                message += rest
                    ? " Unauthorized (401) when calling SvarUt, please ensure that %s and the Maskinporten client (difi.move.fiks.ut.rest.maskinporten.*) are correct.".formatted(integration)
                    : " Unauthorized (401) when calling SvarUt, this can be caused by wrong username or password, please ensure that difi.move.fiks.ut.username and difi.move.fiks.ut.password in properties are correct.";
            }

            throw new NextMoveRuntimeException(message, e);
        }
    }
}
