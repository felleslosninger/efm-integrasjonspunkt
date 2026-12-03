package no.difi.meldingsutveksling.status.strategy;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.api.NextMoveQueue;
import no.difi.meldingsutveksling.api.StatusStrategy;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.ks.svarut.ForsendelseStatus;
import no.difi.meldingsutveksling.ks.svarut.SvarUtService;
import no.difi.meldingsutveksling.ks.svarut.SvarUtServiceException;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.sbd.SBDFactory;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.meldingsutveksling.status.MessageStatus;
import no.difi.meldingsutveksling.status.MessageStatusFactory;
import org.jetbrains.annotations.NotNull;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.UndeclaredThrowableException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static no.difi.meldingsutveksling.ServiceIdentifier.DPF;
import static no.difi.meldingsutveksling.nextmove.ArkivmeldingKvitteringType.OK;
import static no.difi.meldingsutveksling.receipt.ReceiptStatus.LEST;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "difi.move.feature.enableDPF", havingValue = "true")
@Order
public class DpfStatusStrategy implements StatusStrategy {

    private final SBDFactory sbdFactory;
    private final NextMoveQueue nextMoveQueue;
    private final SvarUtService svarUtService;
    private final ConversationService conversationService;
    private final MessageStatusFactory messageStatusFactory;
    private final IntegrasjonspunktProperties properties;

    @Override
    @Transactional
    public void checkStatus(@NotNull Set<Conversation> conversations) {
        updateStatuses(conversations);
    }

    public void updateStatuses(Set<Conversation> conversations) {
        // Check for missing ids first
        Map<Conversation, String> forsendelseIds = new LinkedHashMap<>();
        Set<Conversation> missingIds = new HashSet<>();
        // Senders without SvarUt configuration: the lookup fails the same way for all their messages
        Set<String> sendersWithoutConfiguration = new HashSet<>();
        for (Conversation c : conversations) {
            if (sendersWithoutConfiguration.contains(c.getSenderIdentifier())) {
                continue;
            }
            String forsendelseId;
            try {
                forsendelseId = svarUtService.getForsendelseId(c);
            } catch (Exception e) {
                if (stopsPolling(e)) {
                    throw e;
                }
                if (e instanceof SvarUtServiceException) {
                    sendersWithoutConfiguration.add(c.getSenderIdentifier());
                }
                logSvarUtFailure("Could not look up forsendelseId in SvarUt for messageId=%s, sender=%s"
                    .formatted(c.getMessageId(), c.getSenderIdentifier()), e);
                continue;
            }
            if (forsendelseId == null) {
                conversationService.registerStatus(c, noForsendelseId());
                missingIds.add(c);
            } else {
                forsendelseIds.put(c, forsendelseId);
            }
        }
        if (!missingIds.isEmpty()) {
            log.warn("Could not find forsendelseId for the following messages: {}", missingIds.stream()
                .map(Conversation::getMessageId).collect(Collectors.joining(", ")));
        }

        forsendelseIds.entrySet().stream()
            .collect(Collectors.groupingBy(e -> e.getKey().getSenderIdentifier(), Collectors.toMap(Map.Entry::getValue, Map.Entry::getKey)))
            .forEach((sender, idMap) -> {
                getForsendelseStatuser(sender, idMap.keySet()).forEach(s -> {
                    if (s == null) {
                        log.error("Skipped processing status for KS SvarUt forsendelse: status was null");
                        return;
                    }
                    Conversation c = idMap.get(s.id());
                    if (c == null) {
                        log.error("Skipped processing status for KS SvarUt forsendelse: could not resolve eFormidling conversation");
                        return;
                    }
                    MessageStatus status = s.status();

                    if (status == null) {
                        log.debug("Skipped processing status for KS SvarUt forsendelse: status was other than LEST");
                        return;
                    }
                    if (c.getDocumentIdentifier() == null) {
                        log.error("Skipped processing status for KS SvarUt forsendelse: missing document type for eFormidling conversation");
                        return;
                    }
                    if (!c.hasStatus(status)) {
                        if (ReceiptStatus.valueOf(status.getStatus()) == LEST &&
                            c.getDocumentIdentifier().equals(properties.getArkivmelding().getDefaultDocumentType()) &&
                            properties.getArkivmelding().isGenerateArkivmeldingReceipts()) {
                            nextMoveQueue.enqueueIncomingMessage(sbdFactory.createArkivmeldingReceiptFrom(c, OK), DPF);
                        }
                        conversationService.registerStatus(c, status);
                    }

                    if (!c.isPollable()) {
                        svarUtService.deleteForsendelseIdByMessageId(c.getMessageId());
                    }
                });
            });

    }

    private List<ForsendelseStatus> getForsendelseStatuser(String sender, Set<String> forsendelseIds) {
        try {
            return svarUtService.getForsendelseStatuser(sender, forsendelseIds);
        } catch (Exception e) {
            if (stopsPolling(e)) {
                throw e;
            }
            logSvarUtFailure("Could not get statuses from SvarUt for sender=%s".formatted(sender), e);
            return List.of();
        }
    }

    /**
     * A failure in SvarUt or Maskinporten for one sender (e.g. no SvarUt configuration, revoked delegation, timeout)
     * must not stop status polling for the other messages. Database errors stop the poll, since the transaction may
     * then be marked rollback-only, and so does an interrupt (e.g. at shutdown), with the interrupt flag restored.
     */
    private static boolean stopsPolling(Exception e) {
        if (cause(e) instanceof InterruptedException) {
            Thread.currentThread().interrupt();
            return true;
        }
        return e instanceof DataAccessException || e instanceof TransactionException;
    }

    /**
     * fiks-svarut-klient throws Jetty's checked exceptions (timeout, interrupt) undeclared. For advised methods of
     * SvarUtService, such as the @Cacheable getForsendelseId, the CGLIB proxy wraps them in UndeclaredThrowableException.
     */
    private static Throwable cause(Exception e) {
        return e instanceof UndeclaredThrowableException u && u.getUndeclaredThrowable() != null
            ? u.getUndeclaredThrowable()
            : e;
    }

    private static void logSvarUtFailure(String message, Exception e) {
        // Logged on every poll while the message is pollable, so the stack trace only at debug
        log.error("{}. Will retry at next poll: {}", message, cause(e).toString());
        log.debug("SvarUt failure", e);
    }

    private MessageStatus noForsendelseId() {
        return messageStatusFactory.getMessageStatus(ReceiptStatus.FEIL, "forsendelseId finnes ikke i SvarUt.");
    }

    @NotNull
    @Override
    public ServiceIdentifier getServiceIdentifier() {
        return DPF;
    }

    @Override
    public boolean isStartPolling(@NotNull MessageStatus status) {
        return ReceiptStatus.SENDT.toString().equals(status.getStatus());
    }

    @Override
    public boolean isStopPolling(@NotNull MessageStatus status) {
        return false;
    }

}
