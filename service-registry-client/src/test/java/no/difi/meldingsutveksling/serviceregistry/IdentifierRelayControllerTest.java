package no.difi.meldingsutveksling.serviceregistry;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class IdentifierRelayControllerTest {

    private final ServiceRegistryLookup serviceRegistryLookup = mock(ServiceRegistryLookup.class);
    private final IdentifierRelayController controller = new IdentifierRelayController(serviceRegistryLookup);

    @Test
    void identifierRejectedByServiceRegistryGives400() throws ServiceRegistryLookupException {
        when(serviceRegistryLookup.getServiceRecord(any(SRParameter.class)))
                .thenThrow(new ServiceRegistryBadRequestException("http status 400", "Invalid value for 'identifier'", new RuntimeException()));

        ResponseEntity<?> response = controller.getServiceRecord("1234");

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
    }

    @Test
    void otherLookupErrorGives404() throws ServiceRegistryLookupException {
        when(serviceRegistryLookup.getServiceRecord(any(SRParameter.class)))
                .thenThrow(new ServiceRegistryLookupException("no service record"));

        ResponseEntity<?> response = controller.getServiceRecord("123456789");

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }
}
