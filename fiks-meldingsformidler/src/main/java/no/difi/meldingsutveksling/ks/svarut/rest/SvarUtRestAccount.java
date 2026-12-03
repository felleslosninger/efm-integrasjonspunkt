package no.difi.meldingsutveksling.ks.svarut.rest;

import java.util.UUID;

/**
 * Kontoen og integrasjonen et kall til SvarUt gjøres med.
 *
 * @param consumerOrg {@code consumer_org} i Maskinporten-tokenet: {@code null} for egen organisasjon, ellers
 *                    organisasjonen det sendes på vegne av (krever delegering av ks:fiks i Altinn)
 */
record SvarUtRestAccount(String consumerOrg, UUID kontoId, String integrasjonId, String integrasjonPassord) {

    @Override
    public String toString() {
        return "SvarUtRestAccount[consumerOrg=%s, kontoId=%s, integrasjonId=%s]".formatted(consumerOrg, kontoId, integrasjonId);
    }
}
