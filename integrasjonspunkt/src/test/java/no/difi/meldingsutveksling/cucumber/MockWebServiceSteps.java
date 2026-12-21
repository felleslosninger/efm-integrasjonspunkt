package no.difi.meldingsutveksling.cucumber;

import io.cucumber.java.After;
import io.cucumber.java.Before;
import io.cucumber.java.en.And;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import no.difi.meldingsutveksling.ks.svarut.ws.SvarUtWebServiceTemplateSupplier;
import org.springframework.ws.client.core.WebServiceTemplate;
import org.springframework.ws.test.client.MockWebServiceServer;
import org.springframework.ws.test.client.RequestMatchers;
import org.springframework.xml.transform.StringSource;

import java.util.List;
import java.util.Locale;

import static org.springframework.ws.test.client.RequestMatchers.connectionTo;
import static org.springframework.ws.test.client.ResponseCreators.withClientOrSenderFault;
import static org.springframework.ws.test.client.ResponseCreators.withPayload;

@RequiredArgsConstructor
public class MockWebServiceSteps {

    private final MockWebServiceServerCustomizer mockWebServiceServerCustomizer;
    private final SvarUtWebServiceTemplateSupplier svarUtWebServiceTemplateSupplier;
    private final Holder<List<String>> webServicePayloadHolder;

    @Before
    @SneakyThrows
    public void before() {
        mockWebServiceServerCustomizer.customize(getWebServiceTemplate());
    }

    @After
    public void after() {
        mockWebServiceServerCustomizer.getServers().values().forEach(MockWebServiceServer::verify);
        webServicePayloadHolder.reset();
    }

    private MockWebServiceServer getServer() {
        return mockWebServiceServerCustomizer.getServer(getWebServiceTemplate());
    }

    private WebServiceTemplate getWebServiceTemplate() {
        return svarUtWebServiceTemplateSupplier.getWebServiceTemplate();
    }

    @And("^a SOAP request to \"([^\"]*)\" will respond with the following payload:$")
    public void aSOAPRequestToWithActionWillRespondWith(String uri, String responsePayload) {
        getServer().expect(connectionTo(uri))
            .andRespond(withPayload(new StringSource(responsePayload)));
    }

    @And("^a SOAP request to \"([^\"]*)\" with element \"([^\"]*)\" will respond with the following payload:$")
    public void aSOAPRequestToWithRootElementAndActionWillRespondWith(String uri, String root, String responsePayload) {
        getServer().expect(connectionTo(uri))
            .andExpect(RequestMatchers.xpath("//*[local-name()='" + root + "']").exists())
            .andRespond(withPayload(new StringSource(responsePayload)));
    }

    @And("^a SOAP request to \"([^\"]*)\" with element \"([^\"]*)\" will respond with the SOAP fault \"([^\"]*)\"$")
    public void aSOAPRequestToWithRootElementWillRespondWithFault(String uri, String root, String faultReason) {
        getServer().expect(connectionTo(uri))
            .andExpect(RequestMatchers.xpath("//*[local-name()='" + root + "']").exists())
            .andRespond(withClientOrSenderFault(faultReason, Locale.forLanguageTag("no")));
    }
}
