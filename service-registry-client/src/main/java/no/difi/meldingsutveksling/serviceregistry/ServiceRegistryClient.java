package no.difi.meldingsutveksling.serviceregistry;

import com.google.common.base.Strings;
import com.google.common.collect.Maps;
import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.proc.BadJWSException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.config.CacheConfig;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.nextmove.NextMoveRuntimeException;
import no.difi.meldingsutveksling.serviceregistry.client.ServiceRegistryRestClient;
import no.difi.meldingsutveksling.serviceregistry.externalmodel.IdentifierResource;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClientException;

import java.util.List;
import java.util.Map;
import java.util.Set;

@Slf4j
@Component
@RequiredArgsConstructor
public class ServiceRegistryClient {

    private static final Set<Integer> TEMPORARILY_UNAVAILABLE = Set.of(
            HttpStatus.BAD_GATEWAY.value(), HttpStatus.SERVICE_UNAVAILABLE.value(), HttpStatus.GATEWAY_TIMEOUT.value());

    private final ServiceRegistryRestClient client;
    private final SasKeyRepository sasKeyRepository;
    private final ObjectMapper objectMapper;
    private final IntegrasjonspunktProperties props;

    @Cacheable(CacheConfig.CACHE_LOAD_IDENTIFIER_RESOURCE)
    public IdentifierResource loadIdentifierResource(SRParameter parameter) throws ServiceRegistryLookupException {
        String identifierResourceString = getIdentifierResourceString(parameter);

        try {
            return objectMapper.readValue(identifierResourceString, IdentifierResource.class);
        } catch (JacksonException e) {
            throw new ServiceRegistryLookupException(
                    "Parsing response as a IdentifierResource JSON object failed. Content is: %s".formatted(identifierResourceString)
                    , e);
        }
    }

    private String getIdentifierResourceString(SRParameter parameter) throws ServiceRegistryLookupException {
        if(!props.getFeature().isEnableDsfPrintLookup()) {
            //Default value in SR is true. If you want to avoid DSF lookup set this property to false.
            parameter.setPrint(props.getFeature().isEnableDsfPrintLookup());
        }
        try {
            return client.getResource(parameter.getUrlTemplate(), parameter.getUrlVariables());
        } catch (HttpClientErrorException httpException) {
            if (httpException.getStatusCode() == HttpStatus.NOT_FOUND) {
                throw new NotFoundInServiceRegistryException(parameter);
            }
            String errorDescription = getErrorDescription(httpException);
            String message = errorDescription == null
                    ? "Caught exception when looking up service record with parameter %s, http status: %s (%s)".formatted(
                            parameter, httpException.getStatusCode(), httpException.getStatusText())
                    : "Caught exception when looking up service record with parameter %s, http status %s (%s): %s".formatted(
                            parameter, httpException.getStatusCode(), httpException.getStatusText(), errorDescription);
            if (httpException.getStatusCode() == HttpStatus.BAD_REQUEST) {
                throw new ServiceRegistryBadRequestException(message,
                        errorDescription == null ? httpException.getStatusText() : errorDescription, httpException);
            }
            throw new ServiceRegistryLookupException(message, httpException);
        } catch (HttpServerErrorException httpException) {
            throw unavailableOrRethrow(httpException, "Service Registry is temporarily unavailable when looking up service record with parameter %s".formatted(parameter));
        } catch (BadJWSException e) {
            log.error("Bad signature in service record response", e);
            throw new ServiceRegistryLookupException("Bad signature in response from service registry", e);
        }
    }

    /**
     * @return the error description from Service Registry's error response, or null if the response has none or
     * cannot be parsed. The caller logs the failure, so a parse failure is only logged on debug.
     */
    private String getErrorDescription(HttpClientErrorException e) {
        try {
            ErrorResponse error = objectMapper.readValue(e.getResponseBodyAsByteArray(), ErrorResponse.class);
            return error == null || Strings.isNullOrEmpty(error.getErrorDescription()) ? null : error.getErrorDescription();
        } catch (JacksonException parseException) {
            log.debug("Could not parse error response from service registry: {}", parseException.getMessage());
            return null;
        }
    }

    @Cacheable(CacheConfig.CACHE_SR_VIRKSERT)
    public String getCertificate(String identifier) throws ServiceRegistryLookupException {
        try {
            Map<String, String> params = Maps.newHashMap();
            params.put("identifier", identifier);
            return client.getResource("virksert/{identifier}", params);
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND ||
                e.getStatusCode() == HttpStatus.BAD_REQUEST) {
                String errorDescription = JsonPath.read(e.getResponseBodyAsString(), "$.error_description");
                throw new ServiceRegistryLookupException(errorDescription);
            }
            throw new NextMoveRuntimeException("Error looking up certificate in service registry for identifier " + identifier, e);
        } catch (HttpServerErrorException e) {
            throw unavailableOrRethrow(e, "Service Registry is temporarily unavailable when looking up certificate for identifier %s".formatted(identifier));
        } catch (BadJWSException e) {
            throw new NextMoveRuntimeException("Bad signature in response from service registry", e);
        }
    }

    /**
     * 502, 503 and 504 mean that Service Registry, or something it depends on (e.g. KRR or BRREG), is temporarily
     * unavailable. Other 5xx responses are rethrown unchanged.
     */
    private static RuntimeException unavailableOrRethrow(HttpServerErrorException e, String message) {
        if (TEMPORARILY_UNAVAILABLE.contains(e.getStatusCode().value())) {
            log.warn("{}: http status {}", message, e.getStatusCode());
            return new ServiceRegistryUnavailableException(message, e);
        }
        return e;
    }

    @Cacheable(value = CacheConfig.CACHE_GET_SAS_KEY, sync = true)
    public String getSasKey() {
        try {
            String sasKey = client.getResource("sastoken");
            // persist SAS key in case of ServiceRegistry down time
            sasKeyRepository.deleteAll();
            sasKeyRepository.save(SasKeyWrapper.of(sasKey));
            return sasKey;
        } catch (BadJWSException | RestClientException e) {
            log.error("An error occured when fetching SAS key from ServiceRegistry. Checking for persisted key..", e);
        }

        List<SasKeyWrapper> key = sasKeyRepository.findAll();
        if (key.isEmpty()) {
            throw new SasKeyException("No persisted SAS key found. Need to wait until connection with ServiceRegistry has been re-established..");
        }
        if (key.size() > 1) {
            log.error("SAS key repository should only ever have one entry - deleting all entries..");
            sasKeyRepository.deleteAll();
            throw new SasKeyException("Multiple keys found in repository, waiting for retry");
        }

        log.info("Loading locally persisted SAS key");
        return key.getFirst().saskey;
    }
}
