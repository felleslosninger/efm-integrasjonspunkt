package no.difi.meldingsutveksling.ks.svarut;

import no.difi.meldingsutveksling.config.FiksConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class FiksConfigBindingTest {

    @Test
    void type_rest_binds_without_username() {
        FiksConfig fiks = bind(Map.of(
            "difi.move.fiks.ut.type", "rest",
            "difi.move.fiks.ut.rest.kontoid", "00000000-0000-0000-0000-000000000001",
            "difi.move.fiks.ut.rest.integrasjon-id", "integrasjon"
        ));

        assertThat(fiks.getUt().usesRest()).isTrue();
        assertThat(fiks.getUt().getUsername()).isNull();
        assertThat(fiks.getUt().getRest().getKontoId()).isEqualTo("00000000-0000-0000-0000-000000000001");
        assertThat(fiks.getUt().getRest().getIntegrasjonId()).isEqualTo("integrasjon");
    }

    @Test
    void type_ws_binds() {
        FiksConfig fiks = bind(Map.of("difi.move.fiks.ut.type", "ws"));

        assertThat(fiks.getUt().getType()).isEqualTo(FiksConfig.SvarUt.Type.WS);
        assertThat(fiks.getUt().usesRest()).isFalse();
    }

    @Test
    void type_defaults_to_ws() {
        FiksConfig fiks = bind(Map.of("difi.move.fiks.ut.username", "user"));

        assertThat(fiks.getUt().getType()).isEqualTo(FiksConfig.SvarUt.Type.WS);
        assertThat(fiks.getUt().usesRest()).isFalse();
    }

    private static FiksConfig bind(Map<String, String> properties) {
        return new Binder(new MapConfigurationPropertySource(properties))
            .bind("difi.move.fiks", FiksConfig.class)
            .get();
    }
}
