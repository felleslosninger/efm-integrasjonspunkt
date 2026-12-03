package no.difi.meldingsutveksling.config;

import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;
import lombok.ToString;
import no.difi.move.common.config.KeystoreProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.unit.DataSize;

import java.net.URL;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Data
public class FiksConfig {
    private boolean kryptert = true;

    @Valid
    @NotNull(message = "Certificate properties for FIKS not set.")
    @NestedConfigurationProperty
    private KeystoreProperties keystore;

    SvarUt ut = new SvarUt();
    SvarInn inn = new SvarInn();

    @Data
    @ToString(exclude = "password")
    public static class FiksCredentials {
        @NotEmpty
        private String username;
        @NotEmpty
        private String password;
    }

    @Data
    @ToString(exclude = "password")
    public static class SvarUt {
        @Valid()
        @Pattern(regexp = "^[a-zA-Z0-9\\-\\.øæåØÆÅ]{0,20}$")
        private String konteringsKode;
        private String username;
        private String password;
        private boolean kunDigitalLevering;
        private URL endpointUrl;
        private DataSize uploadSizeLimit;
        private Set<String> ekskluderesFraPrint = Sets.newHashSet();
        private Map<String, FiksCredentials> paaVegneAv = Maps.newHashMap();
        @NotNull
        private Integer defaultTtlHours;
        private Type type = Type.WS;

        private WebService ws = new WebService();
        private REST rest = new REST();

        public boolean usesRest() {
            return type == Type.REST;
        }

        public enum Type {
            WS, REST
        }

        @Data
        public static class WebService {

            private URL endpointUrl;
        }

        @Data
        @ToString(exclude = "integrasjonPassord")
        public static class REST {

            private URL endpointUrl;
            private String kontoId;
            private String integrasjonId;
            private String integrasjonPassord;
            private int idleTimeout = 16 * 60 * 1000;

            /**
             * SvarUt-konto per organisasjonsnummer for forsendelser på vegne av andre organisasjoner. Nøkkelen er
             * organisasjonsnummeret (9 siffer). Settes verken integrasjon-id eller integrasjon-passord, brukes
             * integrasjonen over.
             */
            private Map<String, RestPaaVegneAv> paaVegneAv = Maps.newHashMap();

            @Valid
            @NotNull
            @NestedConfigurationProperty
            private Maskinporten maskinporten;
        }

        @Data
        @ToString(exclude = "integrasjonPassord")
        public static class RestPaaVegneAv {
            private String kontoId;
            private String integrasjonId;
            private String integrasjonPassord;
        }


        @Data
        public static class Maskinporten {

            private String clientId;
            private String tokenUri;
            private String audience;
            private List<String> scopes;
        }
    }

    @Data
    @ToString(exclude = "password")
    public static class SvarInn {
        private boolean enable;
        @NotNull
        private String baseUrl;
        private String username;
        private String password;
        private String fallbackSenderOrgNr;
        @NotNull
        private String process;
        @NotNull
        private String documentType;
        @NotNull
        private Integer connectTimeout;
        @NotNull
        private Integer readTimeout;
        private String orgnr;
        private Map<String, FiksCredentials> paaVegneAv = Maps.newHashMap();
    }
}
