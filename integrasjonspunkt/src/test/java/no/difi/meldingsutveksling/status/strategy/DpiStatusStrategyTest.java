package no.difi.meldingsutveksling.status.strategy;

import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.dpi.MeldingsformidlerClient;
import no.difi.meldingsutveksling.dpi.json.MessageStatusDecorator;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.status.Conversation;
import no.difi.meldingsutveksling.status.MessageStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static no.difi.meldingsutveksling.status.strategy.DpiStatusStrategy.MAX_CONSECUTIVE_FAILURES;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DpiStatusStrategyTest {

    @Mock
    private MeldingsformidlerClient meldingsformidlerClient;
    @Mock
    private ConversationService conversationService;
    @Mock
    private MessageStatusDecorator messageStatusDecorator;

    private DpiStatusStrategy target;

    @BeforeEach
    void setUp() {
        target = new DpiStatusStrategy(meldingsformidlerClient, conversationService, messageStatusDecorator);
        lenient().when(messageStatusDecorator.apply(any(Conversation.class), any(MessageStatus.class)))
                .thenAnswer(i -> i.getArgument(1));
    }

    @Test
    void failure_while_reading_the_statuses_of_one_conversation_does_not_stop_polling_of_the_others() {
        Conversation failing = conversation();
        Conversation ok = conversation();
        MessageStatus mottatt = mottatt();
        // The DPI client fails lazily, when the statuses are consumed
        when(meldingsformidlerClient.hentMeldingStatusListe(failing.getMessageId()))
                .thenReturn(Stream.generate(() -> {
                    throw new IllegalStateException("Status lookup failed");
                }));
        when(meldingsformidlerClient.hentMeldingStatusListe(ok.getMessageId())).thenReturn(Stream.of(mottatt));

        target.checkStatus(new LinkedHashSet<>(List.of(failing, ok)));

        verify(conversationService).registerStatusesWithLock(ok, List.of(mottatt));
    }

    @Test
    void failure_while_registering_the_statuses_of_one_conversation_does_not_stop_polling_of_the_others() {
        Conversation failing = conversation();
        Conversation ok = conversation();
        MessageStatus failingStatus = mottatt();
        MessageStatus okStatus = mottatt();
        when(meldingsformidlerClient.hentMeldingStatusListe(failing.getMessageId())).thenReturn(Stream.of(failingStatus));
        when(meldingsformidlerClient.hentMeldingStatusListe(ok.getMessageId())).thenReturn(Stream.of(okStatus));
        doThrow(new IllegalStateException("Database unavailable"))
                .when(conversationService).registerStatusesWithLock(same(failing), any());

        target.checkStatus(new LinkedHashSet<>(List.of(failing, ok)));

        verify(conversationService).registerStatusesWithLock(same(ok), any());
    }

    @Test
    void remaining_conversations_are_skipped_after_too_many_failures_in_a_row() {
        List<Conversation> conversations = new ArrayList<>();
        for (int i = 0; i < MAX_CONSECUTIVE_FAILURES; i++) {
            Conversation failing = conversation();
            when(meldingsformidlerClient.hentMeldingStatusListe(failing.getMessageId()))
                    .thenThrow(new IllegalStateException("Corner 2 unavailable"));
            conversations.add(failing);
        }
        Conversation skipped = conversation();
        conversations.add(skipped);

        target.checkStatus(new LinkedHashSet<>(conversations));

        verify(meldingsformidlerClient, never()).hentMeldingStatusListe(skipped.getMessageId());
        verify(conversationService, never()).registerStatusesWithLock(any(), any());
    }

    @Test
    void a_successful_conversation_resets_the_count_of_failures_in_a_row() {
        List<Conversation> conversations = new ArrayList<>();
        List<Conversation> oks = new ArrayList<>();
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < MAX_CONSECUTIVE_FAILURES - 1; i++) {
                conversations.add(conversation());
            }
            Conversation ok = conversation();
            conversations.add(ok);
            oks.add(ok);
        }
        when(meldingsformidlerClient.hentMeldingStatusListe(anyString())).thenAnswer(i -> {
            String messageId = i.getArgument(0);
            if (oks.stream().anyMatch(ok -> ok.getMessageId().equals(messageId))) {
                return Stream.of(mottatt());
            }
            throw new IllegalStateException("Status lookup failed");
        });

        target.checkStatus(new LinkedHashSet<>(conversations));

        oks.forEach(ok -> verify(conversationService).registerStatusesWithLock(same(ok), any()));
    }

    private static Conversation conversation() {
        return new Conversation().setMessageId(UUID.randomUUID().toString());
    }

    private static MessageStatus mottatt() {
        return MessageStatus.of(ReceiptStatus.MOTTATT, OffsetDateTime.now());
    }
}
