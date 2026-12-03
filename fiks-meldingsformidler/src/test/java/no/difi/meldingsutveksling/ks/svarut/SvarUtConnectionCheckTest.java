package no.difi.meldingsutveksling.ks.svarut;

import no.difi.meldingsutveksling.config.FiksConfig;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.nextmove.NextMoveRuntimeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@ExtendWith(MockitoExtension.class)
class SvarUtConnectionCheckTest {

    private static final String ORGNR = "910077473";
    private static final String ON_BEHALF_OF = "991825827";

    @Mock private SvarUtService svarUtService;

    private IntegrasjonspunktProperties properties;
    private SvarUtConnectionCheck connectionCheck;

    @BeforeEach
    void setUp() {
        properties = new IntegrasjonspunktProperties()
            .setOrg(new IntegrasjonspunktProperties.Organization().setNumber(ORGNR))
            .setFiks(new FiksConfig());
        connectionCheck = new SvarUtConnectionCheck(svarUtService, properties);
    }

    @Test
    void ws_without_username_skips_own_organization() {
        connectionCheck.checkTheConnection();

        verifyNoInteractions(svarUtService);
    }

    @Test
    void ws_checks_own_organization_and_paa_vegne_av() {
        properties.getFiks().getUt().setUsername("user");
        properties.getFiks().getUt().getPaaVegneAv().put(ON_BEHALF_OF, new FiksConfig.FiksCredentials());

        connectionCheck.checkTheConnection();

        verify(svarUtService).retreiveForsendelseTyper(ORGNR);
        verify(svarUtService).retreiveForsendelseTyper(ON_BEHALF_OF);
    }

    @Test
    void rest_checks_own_organization_without_username() {
        properties.getFiks().getUt().setType(FiksConfig.SvarUt.Type.REST);
        properties.getFiks().getUt().getPaaVegneAv().put(ON_BEHALF_OF, new FiksConfig.FiksCredentials());

        connectionCheck.checkTheConnection();

        verify(svarUtService).retreiveForsendelseTyper(ORGNR);
        verifyNoMoreInteractions(svarUtService);
    }

    @Test
    void rest_unauthorized_points_to_rest_properties() {
        properties.getFiks().getUt().setType(FiksConfig.SvarUt.Type.REST);
        given(svarUtService.retreiveForsendelseTyper(ORGNR)).willThrow(new IllegalStateException("Status 401"));

        assertThatExceptionOfType(NextMoveRuntimeException.class)
            .isThrownBy(connectionCheck::checkTheConnection)
            .withMessageContaining("difi.move.fiks.ut.rest.integrasjon-id")
            .withMessageNotContaining("difi.move.fiks.ut.username");
    }
}
