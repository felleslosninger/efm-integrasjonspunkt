package no.difi.meldingsutveksling.status.strategy;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.api.StatusStrategy;
import no.difi.meldingsutveksling.dpi.MeldingsformidlerClient;
import no.difi.meldingsutveksling.dpi.json.MessageStatusDecorator;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.meldingsutveksling.status.MessageStatus;
import org.jetbrains.annotations.NotNull;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "difi.move.feature.enableDPI", havingValue = "true")
@Order
public class DpiStatusStrategy implements StatusStrategy {

    static final int MAX_CONSECUTIVE_FAILURES = 3;

    private final MeldingsformidlerClient meldingsformidlerClient;
    private final ConversationService conversationService;
    private final MessageStatusDecorator messageStatusDecorator;

    @Override
    public void checkStatus(@NotNull Set<Conversation> conversations) {
        // A failure for one conversation must not stop status polling for the remaining DPI conversations. But when
        // several fail in a row, corner 2 or Maskinporten is most likely down or slow, and trying the rest would only
        // hold up the status polling for all channels.
        int consecutiveFailures = 0;
        for (Conversation conversation : conversations) {
            try {
                checkStatus(conversation);
                consecutiveFailures = 0;
            } catch (Exception e) {
                log.warn("Could not check DPI status for messageId={}. Will retry at next poll: {}",
                        conversation.getMessageId(), e.toString());
                log.debug("Could not check DPI status for messageId={}", conversation.getMessageId(), e);
                if (++consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    log.warn("Could not check DPI status for {} messages in a row. Skipping the remaining DPI messages until next poll.",
                            consecutiveFailures);
                    return;
                }
            }
        }
    }

    private void checkStatus(Conversation conversation) {
        List<MessageStatus> statuses = meldingsformidlerClient.hentMeldingStatusListe(conversation.getMessageId())
                .map(messageStatus -> messageStatusDecorator.apply(conversation, messageStatus))
                .toList();
        // The conversation was loaded at the start of the polling run and may be stale by now, e.g. DpiReceiptHandler
        // may have registered MOTTATT and LEVERT in the meantime. Registering against a locked, fresh copy prevents
        // duplicate statuses.
        conversationService.registerStatusesWithLock(conversation, statuses);
    }

    @NotNull
    @Override
    public ServiceIdentifier getServiceIdentifier() {
        return ServiceIdentifier.DPI;
    }

    @Override
    public boolean isStartPolling(@NotNull MessageStatus status) {
        return meldingsformidlerClient.skalPolleMeldingStatus() && ReceiptStatus.SENDT.toString().equals(status.getStatus());
    }

    @Override
    public boolean isStopPolling(@NotNull MessageStatus status) {
        return ReceiptStatus.MOTTATT.toString().equals(status.getStatus())
                || ReceiptStatus.LEVERT.toString().equals(status.getStatus());
    }
}
