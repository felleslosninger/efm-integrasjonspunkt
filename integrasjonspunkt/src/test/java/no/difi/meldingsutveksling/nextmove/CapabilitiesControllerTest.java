package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.clock.ClockConfig;
import no.difi.meldingsutveksling.config.IntegrasjonspunktHandlerExceptionResolver;
import no.difi.meldingsutveksling.config.JacksonConfig;
import no.difi.meldingsutveksling.domain.MeldingsUtvekslingRuntimeException;
import no.difi.meldingsutveksling.nextmove.v2.CapabilitiesController;
import no.difi.meldingsutveksling.nextmove.v2.CapabilitiesFactory;
import no.difi.meldingsutveksling.oauth2.Oauth2ClientSecurityConfig;
import no.difi.meldingsutveksling.serviceregistry.ServiceRegistryBadRequestException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.result.MockMvcResultHandlers;

import static no.difi.meldingsutveksling.nextmove.CapabilityTestData.capabilitiesDPI;
import static no.difi.meldingsutveksling.nextmove.CapabilityTestData.capabilitiesDPO;
import static no.difi.meldingsutveksling.nextmove.RestDocumentationCommon.capabilitiesDescriptors;
import static no.difi.meldingsutveksling.nextmove.RestDocumentationCommon.getDefaultHeaderDescriptors;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.springframework.restdocs.headers.HeaderDocumentation.requestHeaders;
import static org.springframework.restdocs.mockmvc.MockMvcRestDocumentation.document;
import static org.springframework.restdocs.mockmvc.RestDocumentationRequestBuilders.get;
import static org.springframework.restdocs.operation.preprocess.Preprocessors.*;
import static org.springframework.restdocs.payload.PayloadDocumentation.responseFields;
import static org.springframework.restdocs.request.RequestDocumentation.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import({ClockConfig.class, JacksonConfig.class, JacksonMockitoConfig.class, IntegrasjonspunktHandlerExceptionResolver.class})
@WebMvcTest({Oauth2ClientSecurityConfig.class, CapabilitiesController.class})
@AutoConfigureMoveRestDocs
@ActiveProfiles("test")
public class CapabilitiesControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private CapabilitiesFactory capabilitiesFactory;

    @Test
    public void getCapabilitiesDPI() throws Exception {
        given(capabilitiesFactory.getCapabilities(anyString(), isNull(), isNull())).willReturn(capabilitiesDPI());

        mvc.perform(
                get("/api/capabilities/{receiverIdentifier}", "01017012345")
                        .with(SecurityMockMvcRequestPostProcessors.httpBasic("testuser", "testpassword"))
                        .accept(MediaType.APPLICATION_JSON)
        )
                .andDo(MockMvcResultHandlers.print())
                .andExpect(status().isOk())
                .andDo(document("capabilities/dpi",
                        preprocessRequest(prettyPrint()),
                        preprocessResponse(prettyPrint()),
                        requestHeaders(
                                getDefaultHeaderDescriptors()
                        ),
                        pathParameters(
                                parameterWithName("receiverIdentifier").optional().description("The receiverIdentifier to get the capabilities for.")
                        ),
                        queryParameters(
                                parameterWithName("securityLevel").optional().description("An optional security level. Is an integer like 1, 2, 3 or 4.")
                        ),
                        responseFields(capabilitiesDescriptors())
                        )
                );

        verify(capabilitiesFactory).getCapabilities(eq("01017012345"), isNull(), isNull());
    }

    @Test
    public void getCapabilitiesDPIWithSecurityLevel() throws Exception {
        given(capabilitiesFactory.getCapabilities(anyString(), any(Integer.class), isNull())).willReturn(capabilitiesDPI());

        mvc.perform(
                get("/api/capabilities/{receiverIdentifier}", "01017012345")
                        .with(SecurityMockMvcRequestPostProcessors.httpBasic("testuser", "testpassword"))
                        .param("securityLevel", "4")
                        .accept(MediaType.APPLICATION_JSON)
        )
                .andDo(MockMvcResultHandlers.print())
                .andExpect(status().isOk())
                .andDo(document("capabilities/dpi/security-level",
                        preprocessRequest(prettyPrint()),
                        preprocessResponse(prettyPrint()),
                        requestHeaders(
                                getDefaultHeaderDescriptors()
                        ),
                        pathParameters(
                                parameterWithName("receiverIdentifier").optional().description("The receiverIdentifier to get the capabilities for - Should not include ICD.")
                        ),
                        queryParameters(
                                parameterWithName("securityLevel").optional().description("An optional security level. Is an integer like 1, 2, 3 or 4.")
                        ),
                        responseFields(capabilitiesDescriptors())
                        )
                );

        verify(capabilitiesFactory).getCapabilities(eq("01017012345"), eq(4), isNull());
    }

    @Test
    public void getCapabilitiesDPIWithProcess() throws Exception {
        given(capabilitiesFactory.getCapabilities(anyString(), isNull(), anyString())).willReturn(capabilitiesDPI());

        mvc.perform(
                get("/api/capabilities/{receiverIdentifier}", "01017012345")
                        .with(SecurityMockMvcRequestPostProcessors.httpBasic("testuser", "testpassword"))
                        .param("process", "admin-process")
                        .accept(MediaType.APPLICATION_JSON)
        )
                .andDo(MockMvcResultHandlers.print())
                .andExpect(status().isOk())
                .andDo(document("capabilities/dpi/process",
                        preprocessRequest(prettyPrint()),
                        preprocessResponse(prettyPrint()),
                        requestHeaders(
                                getDefaultHeaderDescriptors()
                        ),
                        pathParameters(
                                parameterWithName("receiverIdentifier").optional().description("The receiverIdentifier to get the capabilities for - Should not include ICD.")
                        ),
                        queryParameters(
                                parameterWithName("process").optional().description("An optional parameter to retrieve a specific process.")
                        ),
                        responseFields(capabilitiesDescriptors())
                        )
                );

        verify(capabilitiesFactory).getCapabilities(eq("01017012345"), isNull(), eq("admin-process"));
    }

    @Test
    public void getCapabilitiesDPO() throws Exception {
        given(capabilitiesFactory.getCapabilities(anyString(), isNull(), isNull())).willReturn(capabilitiesDPO());

        mvc.perform(
                get("/api/capabilities/{receiverIdentifier}", "987654321")
                        .with(SecurityMockMvcRequestPostProcessors.httpBasic("testuser", "testpassword"))
                        .accept(MediaType.APPLICATION_JSON)
        )
                .andDo(MockMvcResultHandlers.print())
                .andExpect(status().isOk())
                .andDo(document("capabilities/dpo",
                        preprocessRequest(prettyPrint()),
                        preprocessResponse(prettyPrint()),
                        requestHeaders(
                                getDefaultHeaderDescriptors()
                        ),
                        pathParameters(
                                parameterWithName("receiverIdentifier").optional().description("The receiverIdentifier to get the capabilities for. Should not include ICD.")
                        ),
                        queryParameters(
                                parameterWithName("securityLevel").optional().description("An optional security level. Is an integer like 1, 2, 3 or 4.")
                        ),
                        responseFields(capabilitiesDescriptors())
                        )
                );

        verify(capabilitiesFactory).getCapabilities(eq("987654321"), isNull(), isNull());
    }

    @Test
    public void getCapabilitiesDPOWithSecurityLevel() throws Exception {
        given(capabilitiesFactory.getCapabilities(anyString(), any(Integer.class), isNull())).willReturn(capabilitiesDPO());

        mvc.perform(
                get("/api/capabilities/{receiverIdentifier}", "987654321")
                        .with(SecurityMockMvcRequestPostProcessors.httpBasic("testuser", "testpassword"))
                        .param("securityLevel", "4")
                        .accept(MediaType.APPLICATION_JSON)
        )
                .andDo(MockMvcResultHandlers.print())
                .andExpect(status().isOk())
                .andDo(document("capabilities/dpo/security-level",
                        preprocessRequest(prettyPrint()),
                        preprocessResponse(prettyPrint()),
                        requestHeaders(
                                getDefaultHeaderDescriptors()
                        ),
                        pathParameters(
                                parameterWithName("receiverIdentifier").optional().description("The receiverIdentifier to get the capabilities for.")
                        ),
                        queryParameters(
                                parameterWithName("securityLevel").optional().description("An optional security level. Is an integer like 1, 2, 3 or 4.")
                        ),
                        responseFields(capabilitiesDescriptors())
                        )
                );

        verify(capabilitiesFactory).getCapabilities(eq("987654321"), eq(4), isNull());
    }

    @Test
    public void getCapabilitiesDPOWithProcess() throws Exception {
        given(capabilitiesFactory.getCapabilities(anyString(), isNull(), anyString())).willReturn(capabilitiesDPO());

        mvc.perform(
                get("/api/capabilities/{receiverIdentifier}", "987654321")
                        .with(SecurityMockMvcRequestPostProcessors.httpBasic("testuser", "testpassword"))
                        .param("process", "admin-process")
                        .accept(MediaType.APPLICATION_JSON)
        )
                .andDo(MockMvcResultHandlers.print())
                .andExpect(status().isOk())
                .andDo(document("capabilities/dpo/process",
                        preprocessRequest(prettyPrint()),
                        preprocessResponse(prettyPrint()),
                        requestHeaders(
                                getDefaultHeaderDescriptors()
                        ),
                        pathParameters(
                                parameterWithName("receiverIdentifier").optional().description("The receiverIdentifier to get the capabilities for.")
                        ),
                        queryParameters(
                                parameterWithName("process").optional().description("An optional parameter to retrieve a specific process.")
                        ),
                        responseFields(capabilitiesDescriptors())
                        )
                );

        verify(capabilitiesFactory).getCapabilities(eq("987654321"), isNull(), eq("admin-process"));
    }

    @Test
    public void getCapabilitiesWithIdentifierRejectedByServiceRegistryGives400() throws Exception {
        given(capabilitiesFactory.getCapabilities(anyString(), isNull(), isNull())).willThrow(new MeldingsUtvekslingRuntimeException(
                new ServiceRegistryBadRequestException("http status 400", "Invalid value for 'identifier'", new RuntimeException())));

        mvc.perform(
                get("/api/capabilities/{receiverIdentifier}", "1234")
                        .with(SecurityMockMvcRequestPostProcessors.httpBasic("testuser", "testpassword"))
                        .accept(MediaType.APPLICATION_JSON)
        )
                .andDo(MockMvcResultHandlers.print())
                .andExpect(status().isBadRequest())
                .andExpect(status().reason("ServiceRegistry rejected the lookup: Invalid value for 'identifier'"));
    }
}
