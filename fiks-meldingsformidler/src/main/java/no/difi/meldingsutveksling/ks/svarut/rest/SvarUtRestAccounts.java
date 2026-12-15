package no.difi.meldingsutveksling.ks.svarut.rest;

import no.difi.meldingsutveksling.config.FiksConfig;
import no.difi.meldingsutveksling.ks.svarut.MissingSvarUtAccountException;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.google.common.base.Strings.isNullOrEmpty;

/**
 * Finner kontoen og integrasjonen en avsender skal bruke mot SvarUt. Egen organisasjon bruker
 * difi.move.fiks.ut.rest.kontoid/integrasjon-id/integrasjon-passord og et Maskinporten-token uten
 * {@code consumer_org}. Andre organisasjoner må være satt opp under difi.move.fiks.ut.rest.paa-vegne-av,
 * og får et token med {@code consumer_org} lik organisasjonsnummeret.
 */
class SvarUtRestAccounts {

    private static final Pattern ORGNR = Pattern.compile("\\d{9}");

    private final String ownOrgnr;
    private final SvarUtRestAccount ownAccount;
    private final Map<String, SvarUtRestAccount> paaVegneAv = new HashMap<>();

    SvarUtRestAccounts(String ownOrgnr, FiksConfig.SvarUt.REST rest) {
        this.ownOrgnr = ownOrgnr;
        this.ownAccount = new SvarUtRestAccount(null, toUUID(rest.getKontoId(), "difi.move.fiks.ut.rest.kontoid"),
            rest.getIntegrasjonId(), rest.getIntegrasjonPassord());
        rest.getPaaVegneAv().forEach((orgnr, config) -> paaVegneAv.put(orgnr, toAccount(orgnr, config, rest)));
    }

    private SvarUtRestAccount toAccount(String orgnr, FiksConfig.SvarUt.RestPaaVegneAv config, FiksConfig.SvarUt.REST rest) {
        String property = "difi.move.fiks.ut.rest.paa-vegne-av.%s".formatted(orgnr);
        if (!ORGNR.matcher(orgnr).matches()) {
            throw new IllegalStateException("%s: the key must be an organization number with 9 digits, without prefix".formatted(property));
        }
        if (orgnr.equals(ownOrgnr)) {
            throw new IllegalStateException("%s: the own organization uses difi.move.fiks.ut.rest.kontoid, and must not be listed here".formatted(property));
        }
        boolean ownIntegration = !isNullOrEmpty(config.getIntegrasjonId());
        if (ownIntegration == isNullOrEmpty(config.getIntegrasjonPassord())) {
            throw new IllegalStateException("%s.integrasjon-id and %s.integrasjon-passord must both be set, or both be left out".formatted(property, property));
        }
        return new SvarUtRestAccount(orgnr,
            toUUID(config.getKontoId(), property + ".kontoid"),
            ownIntegration ? config.getIntegrasjonId() : rest.getIntegrasjonId(),
            ownIntegration ? config.getIntegrasjonPassord() : rest.getIntegrasjonPassord());
    }

    SvarUtRestAccount ownAccount() {
        return ownAccount;
    }

    SvarUtRestAccount forSender(String senderOrgnr) {
        if (senderOrgnr == null || senderOrgnr.equals(ownOrgnr)) {
            return ownAccount;
        }
        SvarUtRestAccount account = paaVegneAv.get(senderOrgnr);
        if (account == null) {
            throw new MissingSvarUtAccountException(
                "No SvarUt account for sender %s: add it under difi.move.fiks.ut.rest.paa-vegne-av".formatted(senderOrgnr));
        }
        return account;
    }

    private static UUID toUUID(String kontoId, String property) {
        if (isNullOrEmpty(kontoId)) {
            throw new IllegalStateException("%s must be set when difi.move.fiks.ut.type=rest".formatted(property));
        }
        try {
            return UUID.fromString(kontoId);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("%s is not a valid UUID: %s".formatted(property, kontoId), e);
        }
    }
}
