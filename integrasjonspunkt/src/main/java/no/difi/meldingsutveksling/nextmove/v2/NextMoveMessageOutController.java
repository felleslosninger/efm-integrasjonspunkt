package no.difi.meldingsutveksling.nextmove.v2;

import com.querydsl.core.types.Predicate;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.NextMoveConsts;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.exceptions.DuplicateFilenameException;
import no.difi.meldingsutveksling.exceptions.MultipartFileToLargeException;
import no.difi.meldingsutveksling.exceptions.TimeToLiveException;
import no.difi.meldingsutveksling.logging.Audit;
import no.difi.meldingsutveksling.nextmove.NextMoveOutMessage;
import org.slf4j.MDC;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.querydsl.binding.QuerydslPredicate;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartRequest;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static no.difi.meldingsutveksling.logging.NextMoveMessageMarkers.markerFrom;

@RestController
@Validated
@RequestMapping("/api/messages/out")
@Slf4j
@RequiredArgsConstructor
public class NextMoveMessageOutController {

    private static final int MAX_SIZE = 5 * 1024 * 1024;

    private final NextMoveMessageService messageService;
    private final OnBehalfOfNormalizer onBehalfOfNormalizer;

    @PostMapping(value = "multipart", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public StandardBusinessDocument createAndSendMessage(@RequestParam @NotNull @Valid StandardBusinessDocument sbd,
                                                         @RequestHeader(value = HttpHeaders.USER_AGENT, required = false) String userAgent,
                                                         MultipartRequest multipartRequest) {
        MDC.put(NextMoveConsts.CORRELATION_ID, sbd.getMessageId());
        MDC.put(HttpHeaders.USER_AGENT, userAgent);
        onBehalfOfNormalizer.normalize(sbd);
        List<MultipartFile> files = multipartRequest.getMultiFileMap().values().stream()
            .flatMap(Collection::stream)
            .toList();


        // Check for max size
        files.stream()
            .filter(p -> p.getSize() > MAX_SIZE)
            .findAny()
            .ifPresent(p -> {
                throw new MultipartFileToLargeException(p.getOriginalFilename(), MAX_SIZE);
            });

        // Check for duplicate filenames
        List<String> filenames = files.stream()
            .map(MultipartFile::getOriginalFilename)
            .toList();
        filenames.stream()
            .filter(f -> Collections.frequency(filenames, f) > 1)
            .reduce((a, b) -> a + ", " + b)
            .ifPresent(d -> {
                throw new DuplicateFilenameException(d);
            });

        NextMoveOutMessage message = messageService.createMessage(sbd, files);
        auditCreated(message);
        messageService.sendMessage(message.getId());
        auditQueuedForSending(message);
        return message.getSbd();
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional(noRollbackFor = TimeToLiveException.class)
    public StandardBusinessDocument createMessage(@Valid @RequestBody StandardBusinessDocument sbd,
                                                  @RequestHeader(value = HttpHeaders.USER_AGENT, required = false) String userAgent) {
        MDC.put(NextMoveConsts.CORRELATION_ID, sbd.getMessageId());
        MDC.put(HttpHeaders.USER_AGENT, userAgent);
        onBehalfOfNormalizer.normalize(sbd);
        NextMoveOutMessage message = messageService.createMessage(sbd);
        auditCreated(message);
        return message.getSbd();
    }

    @GetMapping
    @Transactional(readOnly = true)
    public Page<StandardBusinessDocument> getMessages(@QuerydslPredicate(root = NextMoveOutMessage.class) Predicate predicate,
                                                      @PageableDefault Pageable pageable) {
        return messageService.findMessages(predicate, pageable)
            .map(NextMoveOutMessage::getSbd);
    }

    @GetMapping("/{messageId}")
    @Transactional(readOnly = true)
    public StandardBusinessDocument getMessage(@PathVariable String messageId) {
        MDC.put(NextMoveConsts.CORRELATION_ID, messageId);
        return messageService.getMessage(messageId).getSbd();
    }

    @DeleteMapping("/{messageId}")
    @Transactional
    public void deleteMessage(@PathVariable String messageId) {
        MDC.put(NextMoveConsts.CORRELATION_ID, messageId);
        Optional<NextMoveOutMessage> message = messageService.findMessage(messageId);
        messageService.deleteMessage(messageId);
        message.ifPresentOrElse(
            m -> Audit.info("Message [id=%s, serviceIdentifier=%s] deleted by client".formatted(m.getMessageId(), m.getServiceIdentifier()), markerFrom(m)),
            // The id is whatever the client put in the path - keep it from breaking up the log line
            () -> Audit.info("Client requested deletion of message [id=%s], which is not among the outgoing messages"
                .formatted(messageId.replaceAll("\\p{Cntrl}", "_"))));
    }

    @PutMapping(value = "/{messageId}")
    public void uploadFile(@PathVariable String messageId,
                           @RequestHeader(HttpHeaders.CONTENT_TYPE) String contentType,
                           @RequestHeader(HttpHeaders.CONTENT_DISPOSITION) String contentDisposition,
                           @RequestParam(required = false) String title,
                           HttpServletRequest request) {
        MDC.put(NextMoveConsts.CORRELATION_ID, messageId);
        NextMoveOutMessage message = messageService.getMessage(messageId);
        messageService.addFile(message, new NextMoveUploadedFile(contentType, contentDisposition, title, request));
    }

    @PostMapping("/{messageId}")
    public void sendMessage(@PathVariable String messageId) {
        MDC.put(NextMoveConsts.CORRELATION_ID, messageId);
        NextMoveOutMessage message = messageService.getMessage(messageId);
        messageService.sendMessage(message);
        auditQueuedForSending(message);
    }

    // The audit lines identify the message by id and channel only. Sender and receiver are in the marker fields,
    // where a national identity number is hashed - never put them in the text.
    private static void auditCreated(NextMoveOutMessage message) {
        Audit.info("Message [id=%s, serviceIdentifier=%s] created by client".formatted(message.getMessageId(), message.getServiceIdentifier()),
            markerFrom(message));
    }

    private static void auditQueuedForSending(NextMoveOutMessage message) {
        Audit.info("Message [id=%s, serviceIdentifier=%s] queued for sending by client".formatted(message.getMessageId(), message.getServiceIdentifier()),
            markerFrom(message));
    }
}
