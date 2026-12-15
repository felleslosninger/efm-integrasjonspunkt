package no.difi.meldingsutveksling.status.service;

import com.fasterxml.jackson.annotation.JsonView;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import no.difi.meldingsutveksling.NextMoveConsts;
import no.difi.meldingsutveksling.exceptions.ConversationNotFoundException;
import no.difi.meldingsutveksling.exceptions.MessageNotFoundException;
import no.difi.meldingsutveksling.logging.Audit;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.meldingsutveksling.status.ConversationQueryInput;
import no.difi.meldingsutveksling.status.ConversationRepository;
import no.difi.meldingsutveksling.view.Views;
import org.slf4j.MDC;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Optional;

import static no.difi.meldingsutveksling.nextmove.ConversationDirection.OUTGOING;
import static no.difi.meldingsutveksling.status.ConversationMarker.markerFrom;

@RestController
@Validated
@RequiredArgsConstructor
@RequestMapping("/api/conversations")
public class ConversationController {

    private final ConversationRepository conversationRepository;

    @GetMapping
    @JsonView(Views.Conversation.class)
    @Transactional
    public Page<Conversation> find(
            @Valid ConversationQueryInput input,
            @PageableDefault(sort = "lastUpdate", direction = Sort.Direction.DESC) Pageable pageable
    ) {
        return conversationRepository.findWithMessageStatuses(input, pageable);
    }

    @GetMapping("{id}")
    @JsonView(Views.Conversation.class)
    @Transactional
    public Conversation getById(
            @PathVariable Long id) {
        return conversationRepository.findByIdAndDirection(id, OUTGOING)
                .orElseThrow(() -> new ConversationNotFoundException(id));
    }

    @DeleteMapping("{id}")
    @Transactional
    public void deleteById(@PathVariable Long id) {
        Optional<Conversation> conversation = conversationRepository.findById(id);
        conversation.ifPresent(c -> MDC.put(NextMoveConsts.CORRELATION_ID, c.getMessageId()));
        conversationRepository.deleteById(id);
        conversation.ifPresentOrElse(
            ConversationController::auditDeleted,
            () -> Audit.info("Client requested deletion of conversation [id=%d], which does not exist".formatted(id)));
    }

    @GetMapping("messageId/{messageId}")
    @JsonView(Views.Conversation.class)
    @Transactional
    public Conversation getByMessageId(
            @PathVariable String messageId) {
        return conversationRepository.findByMessageIdAndDirection(messageId, OUTGOING)
                .stream()
                .findFirst()
                .orElseThrow(() -> new MessageNotFoundException(messageId));
    }

    @DeleteMapping("messageId/{messageId}")
    @Transactional
    public void deleteByMessageId(@PathVariable String messageId) {
        MDC.put(NextMoveConsts.CORRELATION_ID, messageId);
        // Deletes the conversations in both directions, so there may be more than one
        List<Conversation> conversations = conversationRepository.findByMessageId(messageId);
        conversationRepository.deleteByMessageId(messageId);
        if (conversations.isEmpty()) {
            // The id is whatever the client put in the path - keep it from breaking up the log line
            Audit.info("Client requested deletion of conversations with messageId=%s, but there are none"
                .formatted(messageId.replaceAll("\\p{Cntrl}", "_")));
        }
        conversations.forEach(ConversationController::auditDeleted);
    }

    @GetMapping("queue")
    @JsonView(Views.Conversation.class)
    @Transactional
    public Page<Conversation> queuedConversations(@PageableDefault(sort = "lastUpdate", direction = Sort.Direction.DESC) Pageable pageable) {
        return conversationRepository.findByPollable(true, pageable);
    }

    // A deleted conversation can explain why a message still in the queue can not get its status registered.
    // The text identifies the conversation by id, messageId, channel and direction only. Sender and receiver are in
    // the marker fields, where a national identity number is hashed - never put them in the text.
    private static void auditDeleted(Conversation conversation) {
        Audit.info("Conversation [id=%d, messageId=%s, serviceIdentifier=%s, direction=%s] deleted by client".formatted(
                conversation.getId(), conversation.getMessageId(), conversation.getServiceIdentifier(), conversation.getDirection()),
            markerFrom(conversation));
    }

}
