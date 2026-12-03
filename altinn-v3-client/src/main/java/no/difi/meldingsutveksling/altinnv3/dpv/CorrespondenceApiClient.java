package no.difi.meldingsutveksling.altinnv3.dpv;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.altinnv3.ProblemDetailsParser;
import no.difi.meldingsutveksling.altinnv3.token.TokenProducer;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.digdir.altinn3.correspondence.model.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Component
@ConditionalOnProperty(name = "difi.move.feature.enableDPV", havingValue = "true")
@RequiredArgsConstructor
public class CorrespondenceApiClient {

    @Qualifier("DpvTokenProducer")
    private final TokenProducer tokenProducer;
    private final DotNotationFlattener jsonFlatter;
    private final IntegrasjonspunktProperties props;

    private JsonMapper objectMapper = JsonMapper.builder()
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        .addModule(new SimpleModule()
            .addDeserializer(OffsetDateTime.class, new AltinnOffsetDateTimeDeserializer()))
        .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
        .build();

    private RestClient restClient = RestClient.builder()
        .defaultStatusHandler(HttpStatusCode::isError, this::getCorrespondenceApiException)
        .messageConverters(this::addJacksonAsConverter)
        .build();

    private static List<String> scopes = List.of("eformidling:dpv");

    private String correspondenceServiceUrl;

    @PostConstruct
    public void init() {
        correspondenceServiceUrl = props.getDpv().getCorrespondenceServiceUrl();
    }

    public void connectionTest() {
        restClient.get()
            .uri(props.getDpv().getHealthCheckUrl())
            .header("Accept", "application/json")
            .retrieve()
            .toBodilessEntity()
        ;
    }

    public AttachmentDetailsExt getAttachmentDetails(UUID attachmentId) {
        String accessToken = tokenProducer.produceToken(scopes);

        return restClient.get()
            .uri(correspondenceServiceUrl + "/attachment/{attachmentId}/details", attachmentId)
            .header("Authorization", "Bearer " + accessToken)
            .header("Accept", "application/json")
            .retrieve()
            .body(AttachmentDetailsExt.class)
            ;
    }

    // dette er en "tung" operasjon hos Altinn (påvirker Dialogporten og Notification også), bruk med måte
    public CorrespondenceDetailsExt getCorrespondenceDetails(UUID correspondenceId) {
        String accessToken = tokenProducer.produceToken(scopes);
        log.debug("Fetching details for correspondenceId {} from Altinn Correspondence API", correspondenceId);
        return restClient.get()
            .uri(correspondenceServiceUrl + "/correspondence/{correspondenceId}/details", correspondenceId)
            .header("Authorization", "Bearer " + accessToken)
            .header("Accept", "application/json")
            .retrieve()
            .body(CorrespondenceDetailsExt.class)
            ;
    }

    // dette er en "rask" operasjon hos Altinn (benytt denne fremfor getCorrespondenceDetails der det er mulig)
    public CorrespondenceOverviewExt getCorrespondenceOverview(UUID correspondenceId) {
        String accessToken = tokenProducer.produceToken(scopes);
        log.debug("Fetching overview for correspondenceId {} from Altinn Correspondence API", correspondenceId);
        return restClient.get()
            .uri(correspondenceServiceUrl + "/correspondence/{correspondenceId}", correspondenceId)
            .header("Authorization", "Bearer " + accessToken)
            .header("Accept", "application/json")
            .retrieve()
            .body(CorrespondenceOverviewExt.class)
            ;
    }

    // brukes til å finne igjen en correspondence etter en 409-konflikt (idempotentKey allerede kjent),
    // siden sendersReference alltid settes til vår egen messageId ved opplasting
    public CorrespondencesExt findCorrespondences(String sendersReference) {
        String accessToken = tokenProducer.produceToken(scopes);

        return restClient.get()
            .uri(correspondenceServiceUrl + "/correspondence?sendersReference={sendersReference}", sendersReference)
            .header("Authorization", "Bearer " + accessToken)
            .header("Accept", "application/json")
            .retrieve()
            .body(CorrespondencesExt.class)
            ;
    }

    public byte[] downloadAttachment(UUID correspondenceId, UUID attachmentId) {
        String accessToken = tokenProducer.produceToken(scopes);

        return restClient.get()
            .uri(correspondenceServiceUrl + "/correspondence/{correspondenceId}/attachment/{attachmentId}/download", correspondenceId, attachmentId)
            .header("Authorization", "Bearer " + accessToken)
            .retrieve()
            .body(byte[].class)
            ;
    }

    public InitializeCorrespondencesResponseExt upload(InitializeCorrespondencesExt request, List<FileUploadRequest> files) {
        String accessToken = tokenProducer.produceToken(scopes);

        Map<String, String> requestValues = jsonFlatter.flatten(request);

        MultipartBodyBuilder builder = new MultipartBodyBuilder();
        requestValues.forEach(builder::part);
        files.forEach(file -> builder
            .part("attachments", file.getFile())
            .filename(file.getBusinessMessageFile().getFilename()));

        var body = builder.build();

        return restClient.post()
            .uri(correspondenceServiceUrl + "/correspondence/upload")
            .header("Authorization", "Bearer " + accessToken)
            .header("Accept", "application/json")
            .contentType(MediaType.MULTIPART_FORM_DATA)
            .body(body)
            .retrieve()
            .body(InitializeCorrespondencesResponseExt.class)
            ;
    }

    void getCorrespondenceApiException(HttpRequest request, ClientHttpResponse response) throws IOException {
        var prefix = "Correspondence api error: %s [%s]".formatted(request.getURI(), request.getURI().getPath());
        byte[] body;
        try {
            body = response.getBody().readAllBytes();
        } catch (IOException e) {
            // Without the body the error code is unknown, so it can't be told whether the error is permanent. Thrown
            // without status code, so that the message is retried, as for other transport errors.
            throw new CorrespondenceApiException("%s: %d, unable to read response body: %s".formatted(
                prefix, response.getStatusCode().value(), e.getMessage()), e);
        }
        var details = ProblemDetailsParser.parse(prefix, response.getStatusCode(), body);
        throw new CorrespondenceApiException(details, response.getStatusCode(), parseErrorCode(body));
    }

    /**
     * Altinn puts its error code (see Errors.cs in altinn-correspondence) in the ProblemDetails body as
     * {@code errorCode}, as a number, e.g. {@code 1036}. A string such as {@code "CORR-01036"} is accepted as well.
     *
     * @return the error code, or null if the body has none
     */
    Integer parseErrorCode(byte[] body) {
        try {
            JsonNode errorCode = objectMapper.readTree(body).get("errorCode");
            if (errorCode == null || errorCode.isNull()) return null;
            if (errorCode.isIntegralNumber()) return errorCode.intValue();
            String digits = errorCode.asString().replaceAll("\\D", "");
            return digits.isEmpty() ? null : Integer.valueOf(digits);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void addJacksonAsConverter(List<HttpMessageConverter<?>> converters) {
        converters.replaceAll(converter -> converter instanceof JacksonJsonHttpMessageConverter
            ? new JacksonJsonHttpMessageConverter(objectMapper)
            : converter);
    }

}
