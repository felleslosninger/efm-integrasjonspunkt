package no.difi.meldingsutveksling.ks.svarut.ws;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import jakarta.xml.soap.MessageFactory;
import jakarta.xml.soap.SOAPConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.http.HttpStatus;
import org.springframework.oxm.jaxb.Jaxb2Marshaller;
import org.springframework.ws.client.support.interceptor.ClientInterceptor;
import org.springframework.ws.soap.saaj.SaajSoapMessageFactory;
import org.springframework.ws.transport.http.HttpUrlConnectionMessageSender;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class SvarUtInternalWebServiceClientIT {

    @RegisterExtension
    static WireMockExtension svarUt = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    private SvarUtInternalWebServiceClient client;

    @BeforeEach
    void setUp() throws Exception {
        client = new SvarUtInternalWebServiceClient();
        client.setDefaultUri(svarUt.baseUrl() + "/tjenester/forsendelseservice/ForsendelsesServiceV9");
        client.setMessageFactory(new SaajSoapMessageFactory(MessageFactory.newInstance(SOAPConstants.SOAP_1_2_PROTOCOL)));
        Jaxb2Marshaller marshaller = new Jaxb2Marshaller();
        marshaller.setContextPath(SendForsendelseMedId.class.getPackage().getName());
        marshaller.afterPropertiesSet();
        client.setMarshaller(marshaller);
        client.setUnmarshaller(marshaller);
        client.setMessageSender(new HttpUrlConnectionMessageSender());
        client.setInterceptors(new ClientInterceptor[]{new SvarUtFaultInterceptor()});
    }

    @Test
    void errorResponseThatIsNotASoapFaultKeepsTheHttpStatus() {
        svarUt.stubFor(post(urlEqualTo("/tjenester/forsendelseservice/ForsendelsesServiceV9"))
                .willReturn(aResponse().withStatus(503).withHeader("Content-Type", "text/html")
                        .withBody("<html><body>Service Unavailable</body></html>")));

        SvarUtTransportException exception = catchThrowableOfType(SvarUtTransportException.class,
                () -> client.sendMessage(new SendForsendelseMedId()));

        assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(exception.getMessage()).contains("503");
    }

    @Test
    void clientErrorKeepsTheHttpStatus() {
        svarUt.stubFor(post(urlEqualTo("/tjenester/forsendelseservice/ForsendelsesServiceV9"))
                .willReturn(aResponse().withStatus(401)));

        SvarUtTransportException exception = catchThrowableOfType(SvarUtTransportException.class,
                () -> client.sendMessage(new SendForsendelseMedId()));

        assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void serverErrorThatIsNotASoapFaultKeepsTheHttpStatus() {
        svarUt.stubFor(post(urlEqualTo("/tjenester/forsendelseservice/ForsendelsesServiceV9"))
                .willReturn(aResponse().withStatus(500).withHeader("Content-Type", "text/html")
                        .withBody("<html><body>Internal Server Error</body></html>")));

        SvarUtTransportException exception = catchThrowableOfType(SvarUtTransportException.class,
                () -> client.sendMessage(new SendForsendelseMedId()));

        assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    /**
     * A SOAP fault is still handled by {@link SvarUtFaultInterceptor}, not as a transport error.
     */
    @Test
    void soapFaultIsHandledByTheFaultInterceptor() {
        svarUt.stubFor(post(urlEqualTo("/tjenester/forsendelseservice/ForsendelsesServiceV9"))
                .willReturn(aResponse().withStatus(500).withHeader("Content-Type", "application/soap+xml; charset=utf-8")
                        .withBody("""
                                <env:Envelope xmlns:env="http://www.w3.org/2003/05/soap-envelope">
                                  <env:Body>
                                    <env:Fault>
                                      <env:Code><env:Value>env:Receiver</env:Value></env:Code>
                                      <env:Reason><env:Text xml:lang="no">Intern feil</env:Text></env:Reason>
                                    </env:Fault>
                                  </env:Body>
                                </env:Envelope>""")));

        assertThatThrownBy(() -> client.sendMessage(new SendForsendelseMedId()))
                .isExactlyInstanceOf(SvarUtFaultInterceptor.SoapFaultException.class);
    }
}
