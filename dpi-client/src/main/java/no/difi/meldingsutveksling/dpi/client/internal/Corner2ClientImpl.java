package no.difi.meldingsutveksling.dpi.client.internal;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.dpi.client.Blame;
import no.difi.meldingsutveksling.dpi.client.DpiException;
import no.difi.meldingsutveksling.dpi.client.domain.GetMessagesInput;
import no.difi.meldingsutveksling.dpi.client.domain.Message;
import no.difi.meldingsutveksling.dpi.client.domain.MessageStatus;
import no.difi.meldingsutveksling.dpi.client.internal.domain.SendMessageInput;
import no.difi.move.common.io.InMemoryWithTempFileFallbackResource;
import no.difi.move.common.io.InMemoryWithTempFileFallbackResourceFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.PrematureCloseException;
import reactor.util.retry.Retry;
import reactor.util.retry.RetrySpec;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@RequiredArgsConstructor
public class Corner2ClientImpl implements Corner2Client {

    // Start of "detail" in the 404 response from GET /messages/out/{messageId}/statuses when corner 2 has no status for
    // the message, e.g. "404006: No document status found for <messageId>". The colon keeps it from matching a UUID.
    private static final String NO_DOCUMENT_STATUS_FOUND = "404006:";

    // A pooled connection may still be closed by corner 2, or something in between, just as it is reused: either
    // gracefully ("Connection prematurely closed BEFORE response") or with a TCP reset ("Connection reset"). Retry such
    // GET requests once, on a new connection. Only when no response was received (WebClientRequestException), so
    // nothing has been emitted or written yet and the retry cannot duplicate data. POST requests are not retried.
    private static final RetrySpec RETRY_ONCE_ON_CONNECTION_CLOSED = Retry.max(1)
            .filter(Corner2ClientImpl::isConnectionClosedBeforeResponse)
            .doBeforeRetry(signal -> {
                WebClientRequestException e = (WebClientRequestException) signal.failure();
                log.info("DPI connection closed before response to {} {} ({}). Retrying once.",
                        e.getMethod(), e.getUri(), String.valueOf(e.getCause()));
            })
            // Fail with the original exception rather than a RetryExhaustedException wrapping it
            .onRetryExhaustedThrow((retrySpec, signal) -> signal.failure());

    private final WebClient webClient;
    private final DpiClientErrorHandler dpiClientErrorHandler;
    private final CreateMaskinportenToken createMaskinportenToken;
    private final CreateMultipart createMultipart;
    private final InMemoryWithTempFileFallbackResourceFactory resourceFactory;
    private final int pageSize;
    private final Duration responseTimeout;

    @Override
    public void sendMessage(SendMessageInput input) {
        webClient.post()
                .uri(uriBuilder -> {
                    uriBuilder.path("/messages/out");
                    Optional.ofNullable(input.getChannel()).ifPresent(p -> uriBuilder.queryParam("kanal", p));
                    return uriBuilder.build();
                })
                .headers(h -> h.setBearerAuth(input.getMaskinportentoken()))
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(BodyInserters.fromMultipartData(createMultipart.createMultipart(input)))
                .retrieve()
                .onStatus(HttpStatusCode::isError, this.dpiClientErrorHandler)
                .toBodilessEntity()
                .timeout(responseTimeout)
                .block();
    }

    @Override
    public Flux<MessageStatus> getMessageStatuses(UUID messageId) {
        return webClient.get()
                .uri("/messages/out/{messageId}/statuses", messageId)
                .headers(h -> h.setBearerAuth(createMaskinportenToken.createMaskinportenTokenForReceiving()))
                .retrieve()
                .onStatus(httpStatus -> httpStatus.isError() && httpStatus != HttpStatus.NOT_FOUND, this.dpiClientErrorHandler)
                .bodyToFlux(MessageStatus.class)
                .retryWhen(RETRY_ONCE_ON_CONNECTION_CLOSED)
                .onErrorResume(WebClientResponseException.NotFound.class, notFound -> {
                    String body = notFound.getResponseBodyAsString();
                    // Corner 2 has no status for the message (yet), e.g. right after it was sent. Any other 404, such
                    // as a wrong base URL, is still an error.
                    if (body.contains(NO_DOCUMENT_STATUS_FOUND)) {
                        log.debug("No DPI status found for messageId={}: {}", messageId, body);
                        return Flux.empty();
                    }
                    return Flux.error(new DpiException("%s:%n%s".formatted(notFound.getMessage(), body), Blame.CLIENT));
                })
                .timeout(responseTimeout);
    }

    @Override
    public Flux<Message> getMessages(GetMessagesInput input) {
        return webClient.get()
                .uri(uriBuilder -> {
                    uriBuilder.path("/messages/in");
                    Optional.ofNullable(input.getSenderId()).ifPresent(p -> uriBuilder.queryParam("avsenderidentifikator", p));
                    Optional.ofNullable(input.getChannel()).ifPresent(p -> uriBuilder.queryParam("kanal", p));
                    uriBuilder.queryParam("page_size", pageSize);
                    return uriBuilder.build();
                })
                .headers(h -> h.setBearerAuth(createMaskinportenToken.createMaskinportenTokenForReceiving()))
                .retrieve()
                .onStatus(HttpStatusCode::isError, this.dpiClientErrorHandler)
                .bodyToFlux(Message.class)
                .retryWhen(RETRY_ONCE_ON_CONNECTION_CLOSED)
                .timeout(responseTimeout);
    }

    @Override
    public InMemoryWithTempFileFallbackResource getCmsEncryptedAsice(URI downloadurl) throws DpiException {
        InMemoryWithTempFileFallbackResource cms = resourceFactory.getResource("dpi-", ".asic.cms");
        Flux<DataBuffer> dataBuffer = webClient.get()
                .uri(downloadurl)
                .headers(h -> h.setBearerAuth(createMaskinportenToken.createMaskinportenTokenForReceiving()))
                .retrieve()
                .onStatus(HttpStatusCode::isError, this.dpiClientErrorHandler)
                .bodyToFlux(DataBuffer.class)
                .retryWhen(RETRY_ONCE_ON_CONNECTION_CLOSED);

        try (OutputStream outputStream = cms.getOutputStream()) {
            DataBufferUtils.write(dataBuffer, outputStream)
                    .share().blockLast(responseTimeout);
        } catch (IOException e) {
            throw new DpiException(
                    "Downloading CMS encrypted archive failed for URL: %s".formatted(downloadurl),
                    e,
                    Blame.CLIENT);
        }

        return cms;
    }

    @Override
    public void markAsRead(UUID messageId) {
        webClient.post()
                .uri("/messages/in/{messageId}/read", messageId)
                .headers(h -> h.setBearerAuth(createMaskinportenToken.createMaskinportenTokenForReceiving()))
                .retrieve()
                .onStatus(httpStatus -> httpStatus.is4xxClientError() && httpStatus != HttpStatus.NOT_FOUND, ClientResponse::createException)
                .onStatus(HttpStatusCode::is5xxServerError, this.dpiClientErrorHandler)
                .toBodilessEntity()
                .onErrorResume(WebClientResponseException.NotFound.class, notFound -> Mono.empty())
                .timeout(responseTimeout)
                .block();
    }

    static boolean isConnectionClosedBeforeResponse(Throwable t) {
        return t instanceof WebClientRequestException
                && (t.getCause() instanceof PrematureCloseException || isConnectionReset(t.getCause()));
    }

    // The type of a reset depends on the transport: the JDK (NIO) throws SocketException("Connection reset"), while
    // native epoll on Linux throws Errors.NativeIoException("recvAddress(..) failed: Connection reset by peer"), which
    // is an IOException but not a SocketException. Hence the message, as in Reactor Netty's own
    // AbortedException.isConnectionReset. Other failures, such as a refused connection, are not retried: no connection
    // was closed, and corner 2 is most likely down.
    private static boolean isConnectionReset(Throwable cause) {
        return cause instanceof IOException
                && cause.getMessage() != null
                && (cause.getMessage().contains("Connection reset") || cause.getMessage().contains("Broken pipe"));
    }

}
