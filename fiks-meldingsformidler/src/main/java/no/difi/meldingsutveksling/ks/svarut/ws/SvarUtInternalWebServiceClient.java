package no.difi.meldingsutveksling.ks.svarut.ws;

import jakarta.xml.bind.JAXBElement;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatusCode;
import org.springframework.ws.WebServiceMessage;
import org.springframework.ws.client.core.WebServiceTemplate;
import org.springframework.ws.client.core.support.WebServiceGatewaySupport;
import org.springframework.ws.transport.WebServiceConnection;
import org.springframework.ws.transport.http.HttpUrlConnection;

import java.io.IOException;
import java.util.List;
import java.util.Set;

@Slf4j
@SuppressWarnings("unchecked")
class SvarUtInternalWebServiceClient extends WebServiceGatewaySupport {

    SvarUtInternalWebServiceClient() {
        setWebServiceTemplate(new SvarUtWebServiceTemplate());
    }

    public String sendMessage(SendForsendelseMedId forsendelse) {
        final JAXBElement<SendForsendelseMedIdResponse> response = (JAXBElement<SendForsendelseMedIdResponse>) getWebServiceTemplate()
            .marshalSendAndReceive(forsendelse);
        return response.getValue().getReturn();
    }

    public String getForsendelseId(String eksternRef) {
        log.debug("No local forsendelseId mapping for messageId={}, performing lookup..", eksternRef);
        List<String> forsendelseIds = getForsendelseIds(eksternRef);
        return forsendelseIds.isEmpty() ? null : forsendelseIds.getFirst();
    }

    /**
     * Id-ene til alle forsendelsene i SvarUt med denne eksternref-en.
     */
    public List<String> getForsendelseIds(String eksternRef) {
        RetrieveForsendelseIdByEksternRef request = RetrieveForsendelseIdByEksternRef.builder().
            withEksternRef(eksternRef).build();

        ObjectFactory objectFactory = new ObjectFactory();
        final JAXBElement<RetrieveForsendelseIdByEksternRefResponse> response =
            (JAXBElement<RetrieveForsendelseIdByEksternRefResponse>)
                getWebServiceTemplate().marshalSendAndReceive(objectFactory.createRetrieveForsendelseIdByEksternRef(request));
        List<String> responseReturn = response.getValue().getReturn();
        return responseReturn == null ? List.of() : responseReturn;
    }

    public List<StatusResult> getForsendelseStatuser(Set<String> forsendelseIds) {
        RetrieveForsendelseStatuser request = RetrieveForsendelseStatuser.builder().withForsendelseider(forsendelseIds).build();

        final JAXBElement<RetrieveForsendelseStatuserResponse> response =
            (JAXBElement<RetrieveForsendelseStatuserResponse>)
                getWebServiceTemplate().marshalSendAndReceive(request);
        return response.getValue().getReturn();
    }

    public List<String> retreiveForsendelseTyper() {
        RetreiveForsendelseTyper request = RetreiveForsendelseTyper.builder().build();
        JAXBElement<RetreiveForsendelseTyper> wrapped = new ObjectFactory().createRetreiveForsendelseTyper(request);
        final JAXBElement<RetreiveForsendelseTyperResponse> response =
            (JAXBElement<RetreiveForsendelseTyperResponse>) getWebServiceTemplate().marshalSendAndReceive(wrapped);
        return response.getValue().getReturn();
    }

    /**
     * Throws {@link SvarUtTransportException} with the HTTP status for an error response that is not a SOAP fault,
     * where {@link WebServiceTemplate} only keeps the status in the message. SOAP faults are handled by
     * {@link SvarUtFaultInterceptor}.
     */
    static class SvarUtWebServiceTemplate extends WebServiceTemplate {

        @Override
        protected Object handleError(WebServiceConnection connection, WebServiceMessage request) throws IOException {
            if (connection instanceof HttpUrlConnection httpConnection) {
                int status = httpConnection.getConnection().getResponseCode();
                // -1 when the response is not valid HTTP, which HttpStatusCode.valueOf does not accept
                if (status >= 100 && status <= 999) {
                    throw new SvarUtTransportException(connection.getErrorMessage(), HttpStatusCode.valueOf(status));
                }
            }
            return super.handleError(connection, request);
        }
    }
}
