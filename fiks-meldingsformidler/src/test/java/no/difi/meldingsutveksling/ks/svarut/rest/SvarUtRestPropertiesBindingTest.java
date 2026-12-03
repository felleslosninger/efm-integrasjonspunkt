package no.difi.meldingsutveksling.ks.svarut.rest;

import no.difi.meldingsutveksling.config.FiksConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Egenskapene slik de står i dokumentasjonen og integrasjonspunkt-local.sample.properties.
 */
class SvarUtRestPropertiesBindingTest {

    @Test
    void bindsPaaVegneAv() {
        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of(
            "difi.move.fiks.ut.rest.kontoid", "5c3a7f6e-3a44-4b2b-8a3b-0e6f7c1d2e3f",
            "difi.move.fiks.ut.rest.paa-vegne-av.991825827.kontoid", "8d1e2f3a-4b5c-4d6e-9f70-8192a3b4c5d6",
            "difi.move.fiks.ut.rest.paa-vegne-av.991825827.integrasjon-id", "annen-integrasjon-id",
            "difi.move.fiks.ut.rest.paa-vegne-av.991825827.integrasjon-passord", "annet-integrasjon-passord",
            "difi.move.fiks.ut.rest.paa-vegne-av.974760673.kontoid", "1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d")));

        FiksConfig.SvarUt.REST rest = binder.bind("difi.move.fiks.ut.rest", FiksConfig.SvarUt.REST.class).get();

        assertThat(rest.getKontoId()).isEqualTo("5c3a7f6e-3a44-4b2b-8a3b-0e6f7c1d2e3f");
        assertThat(rest.getPaaVegneAv()).containsOnlyKeys("991825827", "974760673");
        assertThat(rest.getPaaVegneAv().get("991825827"))
            .isEqualTo(new FiksConfig.SvarUt.RestPaaVegneAv()
                .setKontoId("8d1e2f3a-4b5c-4d6e-9f70-8192a3b4c5d6")
                .setIntegrasjonId("annen-integrasjon-id")
                .setIntegrasjonPassord("annet-integrasjon-passord"));
        assertThat(rest.getPaaVegneAv().get("974760673").getKontoId()).isEqualTo("1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d");
        assertThat(rest.getPaaVegneAv().get("974760673").getIntegrasjonId()).isNull();
    }
}
