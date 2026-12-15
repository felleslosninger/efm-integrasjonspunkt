package no.difi.meldingsutveksling.ks.svarut.rest;

import no.difi.meldingsutveksling.config.FiksConfig;
import no.difi.meldingsutveksling.ks.svarut.MissingSvarUtAccountException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class SvarUtRestAccountsTest {

    private static final String OWN_ORGNR = "910075918";
    private static final String ON_BEHALF_OF = "991825827";
    private static final UUID KONTO_ID = UUID.fromString("5c3a7f6e-3a44-4b2b-8a3b-0e6f7c1d2e3f");
    private static final UUID ON_BEHALF_OF_KONTO_ID = UUID.fromString("8d1e2f3a-4b5c-4d6e-9f70-8192a3b4c5d6");

    private FiksConfig.SvarUt.REST rest;

    @BeforeEach
    void setUp() {
        rest = new FiksConfig.SvarUt.REST()
            .setKontoId(KONTO_ID.toString())
            .setIntegrasjonId("integrasjon-id")
            .setIntegrasjonPassord("integrasjon-passord");
    }

    @Test
    void ownOrganization_usesOwnKontoAndTokenWithoutConsumerOrg() {
        SvarUtRestAccounts accounts = new SvarUtRestAccounts(OWN_ORGNR, rest);

        SvarUtRestAccount expected = new SvarUtRestAccount(null, KONTO_ID, "integrasjon-id", "integrasjon-passord");
        assertThat(accounts.forSender(OWN_ORGNR)).isEqualTo(expected);
        assertThat(accounts.forSender(null)).isEqualTo(expected);
        assertThat(accounts.ownAccount()).isEqualTo(expected);
    }

    @Test
    void paaVegneAv_usesTheirKontoAndConsumerOrg_andFallsBackToOwnIntegration() {
        rest.getPaaVegneAv().put(ON_BEHALF_OF, new FiksConfig.SvarUt.RestPaaVegneAv().setKontoId(ON_BEHALF_OF_KONTO_ID.toString()));

        SvarUtRestAccounts accounts = new SvarUtRestAccounts(OWN_ORGNR, rest);

        assertThat(accounts.forSender(ON_BEHALF_OF))
            .isEqualTo(new SvarUtRestAccount(ON_BEHALF_OF, ON_BEHALF_OF_KONTO_ID, "integrasjon-id", "integrasjon-passord"));
    }

    @Test
    void paaVegneAv_withOwnIntegration() {
        rest.getPaaVegneAv().put(ON_BEHALF_OF, new FiksConfig.SvarUt.RestPaaVegneAv()
            .setKontoId(ON_BEHALF_OF_KONTO_ID.toString())
            .setIntegrasjonId("annen-integrasjon-id")
            .setIntegrasjonPassord("annet-integrasjon-passord"));

        SvarUtRestAccounts accounts = new SvarUtRestAccounts(OWN_ORGNR, rest);

        assertThat(accounts.forSender(ON_BEHALF_OF))
            .isEqualTo(new SvarUtRestAccount(ON_BEHALF_OF, ON_BEHALF_OF_KONTO_ID, "annen-integrasjon-id", "annet-integrasjon-passord"));
    }

    @Test
    void senderWithoutPaaVegneAv_isRejected() {
        SvarUtRestAccounts accounts = new SvarUtRestAccounts(OWN_ORGNR, rest);

        assertThatExceptionOfType(MissingSvarUtAccountException.class)
            .isThrownBy(() -> accounts.forSender(ON_BEHALF_OF))
            .withMessageContaining(ON_BEHALF_OF)
            .withMessageContaining("difi.move.fiks.ut.rest.paa-vegne-av");
    }

    @Test
    void invalidKontoId_failsAtStartup() {
        rest.getPaaVegneAv().put(ON_BEHALF_OF, new FiksConfig.SvarUt.RestPaaVegneAv().setKontoId("ikke-en-uuid"));

        assertThatExceptionOfType(IllegalStateException.class)
            .isThrownBy(() -> new SvarUtRestAccounts(OWN_ORGNR, rest))
            .withMessageContaining("difi.move.fiks.ut.rest.paa-vegne-av.%s.kontoid".formatted(ON_BEHALF_OF));
    }

    @Test
    void missingKontoId_failsAtStartup() {
        rest.setKontoId(null);

        assertThatExceptionOfType(IllegalStateException.class)
            .isThrownBy(() -> new SvarUtRestAccounts(OWN_ORGNR, rest))
            .withMessageContaining("difi.move.fiks.ut.rest.kontoid");
    }

    @Test
    void paaVegneAv_withOnlyIntegrasjonId_failsAtStartup() {
        rest.getPaaVegneAv().put(ON_BEHALF_OF, new FiksConfig.SvarUt.RestPaaVegneAv()
            .setKontoId(ON_BEHALF_OF_KONTO_ID.toString())
            .setIntegrasjonId("annen-integrasjon-id"));

        assertThatExceptionOfType(IllegalStateException.class)
            .isThrownBy(() -> new SvarUtRestAccounts(OWN_ORGNR, rest))
            .withMessageContaining("difi.move.fiks.ut.rest.paa-vegne-av.%s.integrasjon-passord".formatted(ON_BEHALF_OF));
    }

    @Test
    void paaVegneAv_withOnlyIntegrasjonPassord_failsAtStartup() {
        rest.getPaaVegneAv().put(ON_BEHALF_OF, new FiksConfig.SvarUt.RestPaaVegneAv()
            .setKontoId(ON_BEHALF_OF_KONTO_ID.toString())
            .setIntegrasjonPassord("annet-integrasjon-passord"));

        assertThatExceptionOfType(IllegalStateException.class)
            .isThrownBy(() -> new SvarUtRestAccounts(OWN_ORGNR, rest))
            .withMessageContaining("difi.move.fiks.ut.rest.paa-vegne-av.%s.integrasjon-id".formatted(ON_BEHALF_OF));
    }

    @Test
    void paaVegneAv_forOwnOrganization_failsAtStartup() {
        rest.getPaaVegneAv().put(OWN_ORGNR, new FiksConfig.SvarUt.RestPaaVegneAv().setKontoId(ON_BEHALF_OF_KONTO_ID.toString()));

        assertThatExceptionOfType(IllegalStateException.class)
            .isThrownBy(() -> new SvarUtRestAccounts(OWN_ORGNR, rest))
            .withMessageContaining("difi.move.fiks.ut.rest.paa-vegne-av.%s".formatted(OWN_ORGNR));
    }

    @Test
    void paaVegneAv_withIcdPrefix_failsAtStartup() {
        rest.getPaaVegneAv().put("0192:" + ON_BEHALF_OF, new FiksConfig.SvarUt.RestPaaVegneAv().setKontoId(ON_BEHALF_OF_KONTO_ID.toString()));

        assertThatExceptionOfType(IllegalStateException.class)
            .isThrownBy(() -> new SvarUtRestAccounts(OWN_ORGNR, rest))
            .withMessageContaining("9 digits");
    }

    @Test
    void toString_doesNotContainPassword() {
        assertThat(new SvarUtRestAccounts(OWN_ORGNR, rest).ownAccount().toString()).doesNotContain("integrasjon-passord");
    }
}
