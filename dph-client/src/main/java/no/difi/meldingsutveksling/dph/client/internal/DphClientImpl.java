package no.difi.meldingsutveksling.dph.client.internal;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.domain.Iso6523;
import no.difi.meldingsutveksling.dph.client.DphException;
import no.difi.meldingsutveksling.nhn.adapter.model.DeleteNotificationsInput;
import no.difi.meldingsutveksling.nhn.adapter.model.IncomingMessage;
import no.difi.meldingsutveksling.nhn.adapter.model.MessageStatus;
import no.difi.meldingsutveksling.nhn.adapter.model.MultipartNames;
import no.difi.meldingsutveksling.nhn.adapter.model.Notification;
import no.difi.meldingsutveksling.nhn.adapter.model.serialization.KxJson;
import no.difi.move.common.dokumentpakking.PartUtils;
import no.ks.fiks.hdir.FeilmeldingForApplikasjonskvittering;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.codec.multipart.Part;
import org.springframework.util.MultiValueMap;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.netty.http.client.PrematureCloseException;
import reactor.util.retry.Retry;
import reactor.util.retry.RetrySpec;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static kotlinx.serialization.builtins.BuiltinSerializersKt.ListSerializer;
import static no.difi.meldingsutveksling.dph.client.internal.CreateMultipart.APPLICATION_JOSE;

@Slf4j
@RequiredArgsConstructor
public class DphClientImpl implements DphClient {

    // A pooled connection may still be closed by the NHN adapter, or something in between, just as it is reused: either
    // gracefully ("Connection prematurely closed BEFORE response") or with a TCP reset ("Connection reset"). Retry such
    // GET requests once, on a new connection. Only when no response was received (WebClientRequestException), so the
    // retry cannot duplicate data. POST requests are not retried, since the adapter may already have processed the
    // request. (The retrySpec below only retries 5xx responses, so it does not retry these failures.)
    private static final RetrySpec RETRY_ONCE_ON_CONNECTION_CLOSED = Retry.max(1)
        .filter(DphClientImpl::isConnectionClosedBeforeResponse)
        .doBeforeRetry(signal -> {
            WebClientRequestException e = (WebClientRequestException) signal.failure();
            log.info("DPH connection closed before response to {} {} ({}). Retrying once.",
                e.getMethod(), e.getUri(), String.valueOf(e.getCause()));
        })
        // Fail with the original exception rather than a RetryExhaustedException wrapping it
        .onRetryExhaustedThrow((retrySpec, signal) -> signal.failure());

    private final WebClient webClient;
    private final CreateMultipart createMultipart;
    private final DphParcelService parcelService;
    private final DphClientErrorHandler errorHandler;
    private final CreateMaskinportenToken createMaskinportenToken;
    private final RetrySpec retrySpec = Retry.max(3).filter(e -> {
        if (e instanceof DphException de) {
            return de.getStatusCode() != null && de.getStatusCode() >= 500;
        }
        return false;
    });

    @Override
    public List<MessageStatus> getStatus(Iso6523 onBehalfOf, String messageId) {
        return webClient.get()
            .uri("/messages/out/{messageId}/statuses", messageId)
            .headers(h -> h.setBearerAuth(getMaskinportenToken(onBehalfOf)))
            .accept(MediaType.APPLICATION_JSON)
            .retrieve()
            .onStatus(HttpStatusCode::isError, errorHandler)
            .bodyToMono(String.class)
            .map(json -> KxJson.decode(json, ListSerializer(MessageStatus.Companion.serializer())))
            .retryWhen(RETRY_ONCE_ON_CONNECTION_CLOSED)
            .retryWhen(retrySpec)
            .block();
    }

    @Override
    public UUID sendBusinessDocument(Iso6523 onBehalfOf, WrappedPackage wrappedPackage) {
        return webClient.post()
            .uri("/messages/out")
            .headers(h -> h.setBearerAuth(getMaskinportenToken(onBehalfOf)))
            .contentType(MediaType.MULTIPART_FORM_DATA)
            .accept(MediaType.TEXT_PLAIN)
            .body(BodyInserters.fromMultipartData(createMultipart.createMultipart(wrappedPackage)))
            .retrieve()
            .onStatus(HttpStatusCode::isError, errorHandler)
            .bodyToMono(String.class)
            .map(UUID::fromString)
            .block();
    }

    @Override
    public List<Notification> getUnreadNotifications(Iso6523 onBehalfOf, Integer herId, Integer notificationsToFetch) {
        return webClient.get()
            .uri("/notifications/unread", builder -> builder
                .queryParam("herId", herId)
                .queryParamIfPresent("notificationsToFetch", Optional.ofNullable(notificationsToFetch))
                .build())
            .headers(h -> h.setBearerAuth(getMaskinportenToken(onBehalfOf)))
            .accept(MediaType.APPLICATION_JSON)
            .retrieve()
            .onStatus(HttpStatusCode::isError, errorHandler)
            .bodyToMono(String.class)
            .map(json -> KxJson.decode(json, ListSerializer(Notification.Companion.serializer())))
            .retryWhen(RETRY_ONCE_ON_CONNECTION_CLOSED)
            .retryWhen(retrySpec)
            .block();
    }

    @Override
    public void deleteNotifications(Iso6523 onBehalfOf, List<String> notificationIds) {
        webClient.post()
            .uri("/notifications/delete")
            .headers(h -> h.setBearerAuth(getMaskinportenToken(onBehalfOf)))
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(KxJson.encode(new DeleteNotificationsInput(notificationIds), DeleteNotificationsInput.Companion.serializer()))
            .retrieve()
            .onStatus(HttpStatusCode::isError, errorHandler)
            .toBodilessEntity()
            .retryWhen(retrySpec)
            .block();
    }

    @Override
    public IncomingMessage getMessage(Iso6523 onBehalfOf, Integer receiverHerId, String messageId) {
        return webClient.get()
            .uri("/messages/in/{messageId}", builder -> builder
                .queryParam("receiverHerId", receiverHerId)
                .build(messageId))
            .headers(h -> h.setBearerAuth(getMaskinportenToken(onBehalfOf)))
            .accept(MediaType.APPLICATION_JSON)
            .retrieve()
            .onStatus(HttpStatusCode::isError, errorHandler)
            .bodyToMono(String.class)
            .map(json -> KxJson.decode(json, IncomingMessage.Companion.serializer()))
            .retryWhen(RETRY_ONCE_ON_CONNECTION_CLOSED)
            .retryWhen(retrySpec)
            .block();
    }

    @Override
    public WrappedPackage receiveBusinessDocument(Iso6523 onBehalfOf, String jweToken) {
        MultiValueMap<String, Part> parts = Optional.ofNullable(webClient.post()
            .uri("/messages/in")
            .headers(h -> h.setBearerAuth(getMaskinportenToken(onBehalfOf)))
            .contentType(APPLICATION_JOSE)
            .accept(MediaType.MULTIPART_MIXED)
            .bodyValue(jweToken)
            .retrieve()
            .onStatus(HttpStatusCode::isError, errorHandler)
            .bodyToMono(new ParameterizedTypeReference<MultiValueMap<String, Part>>() {
            })
            .retryWhen(retrySpec)
            .block()).orElseThrow(() -> new DphException(FeilmeldingForApplikasjonskvittering.ANNEN_FEIL));

        return new WrappedPackage(PartUtils.toString(Optional.ofNullable(parts.getFirst(MultipartNames.FORRETNINGSMELDING))
            .orElseThrow(() -> new DphException(FeilmeldingForApplikasjonskvittering.ANNEN_FEIL))),
            Optional.ofNullable(parts.getFirst(MultipartNames.DOKUMENTPAKKE))
                .map(parcelService::getEncryptedAsic)
                .orElse(null)
        );
    }

    @Override
    public void markAsDownloaded(Iso6523 onBehalfOf, Integer receiverHerId, String messageId) {
        webClient.post()
            .uri("/messages/in/{messageId}/downloaded", builder -> builder
                .queryParam("receiverHerId", receiverHerId)
                .build(messageId))
            .headers(h -> h.setBearerAuth(getMaskinportenToken(onBehalfOf)))
            .retrieve()
            .onStatus(HttpStatusCode::isError, errorHandler)
            .toBodilessEntity()
            .retryWhen(retrySpec)
            .block();
    }

    @Override
    public String getMaskinportenToken(Iso6523 onBehalfOf) {
        return createMaskinportenToken.createMaskinportenToken(onBehalfOf);
    }

    static boolean isConnectionClosedBeforeResponse(Throwable t) {
        return t instanceof WebClientRequestException
            && (t.getCause() instanceof PrematureCloseException || isConnectionReset(t.getCause()));
    }

    // The type of a reset depends on the transport: the JDK (NIO) throws SocketException("Connection reset"), while
    // native epoll on Linux throws
    // Errors.NativeIoException("recvAddress(..) failed with error(-104): Connection reset by peer"), which is an
    // IOException but not a SocketException. Hence the message, as in Reactor Netty's own
    // AbortedException.isConnectionReset. Other failures, such as a refused connection, are not retried: no connection
    // was closed, and the NHN adapter is most likely down.
    private static boolean isConnectionReset(Throwable cause) {
        return cause instanceof IOException
            && cause.getMessage() != null
            && (cause.getMessage().contains("Connection reset") || cause.getMessage().contains("Broken pipe"));
    }
}
