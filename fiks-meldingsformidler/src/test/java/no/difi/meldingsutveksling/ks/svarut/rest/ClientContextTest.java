package no.difi.meldingsutveksling.ks.svarut.rest;

import no.difi.meldingsutveksling.config.FiksConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class ClientContextTest {

    private static final String OWN_ORGNR = "910075918";
    private static final String ON_BEHALF_OF = "991825827";
    private static final String OTHER = "974760673";

    private ClientContext clientContext;

    @BeforeEach
    void setUp() {
        FiksConfig.SvarUt.REST rest = new FiksConfig.SvarUt.REST().setKontoId(UUID.randomUUID().toString());
        rest.getPaaVegneAv().put(ON_BEHALF_OF, new FiksConfig.SvarUt.RestPaaVegneAv().setKontoId(UUID.randomUUID().toString()));
        rest.getPaaVegneAv().put(OTHER, new FiksConfig.SvarUt.RestPaaVegneAv().setKontoId(UUID.randomUUID().toString()));
        clientContext = new ClientContext(new SvarUtRestAccounts(OWN_ORGNR, rest));
    }

    @Test
    void nestedCalls_restoreTheOuterSender() {
        clientContext.withSenderOrg(ON_BEHALF_OF, outer -> {
            clientContext.withSenderOrg(OTHER, inner -> {
                assertThat(clientContext.getAccount().consumerOrg()).isEqualTo(OTHER);
                return null;
            });
            assertThat(clientContext.getAccount().consumerOrg()).isEqualTo(ON_BEHALF_OF);
            return null;
        });

        assertNoSender();
    }

    @Test
    void exception_clearsTheSender() {
        assertThatExceptionOfType(IllegalStateException.class).isThrownBy(() ->
            clientContext.withSenderOrg(ON_BEHALF_OF, account -> {
                throw new IllegalStateException("feil");
            }));

        assertNoSender();
    }

    private void assertNoSender() {
        assertThatExceptionOfType(IllegalStateException.class).isThrownBy(clientContext::getAccount);
    }
}
