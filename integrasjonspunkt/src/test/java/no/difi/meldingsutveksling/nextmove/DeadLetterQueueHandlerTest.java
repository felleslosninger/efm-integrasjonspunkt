package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.domain.MeldingsUtvekslingRuntimeException;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.nextmove.StandardBusinessDocumentTestData.MessageData;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageService;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.status.MessageStatusFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class DeadLetterQueueHandlerTest {

    private static final byte[] PAYLOAD = "{}".getBytes();
    private static final String MESSAGE_ID = "e5d1a6d2-3b4c-4f5e-8a9b-0c1d2e3f4a5b";

    @Mock private ConversationService conversationService;
    @Mock private ObjectMapper objectMapper;
    @Mock private MessageStatusFactory messageStatusFactory;
    @Mock private DocumentConverter documentConverter;
    @Mock private NextMoveMessageService messageService;

    @InjectMocks private DeadLetterQueueHandler handler;

    @BeforeEach
    void before() {
        given(documentConverter.unmarshallFrom(PAYLOAD)).willThrow(new MeldingsUtvekslingRuntimeException("not an SBD"));
    }

    @Test
    void printMessageWithoutReceiverIsDeletedAndMarkedAsFailed() {
        // DPI print may be sent without receiver identifier, so getReceiver() returns null
        StandardBusinessDocument sbd = StandardBusinessDocumentTestData.createSbd(new MessageData()
                .setProcess("urn:no:difi:profile:digitalpost:vedtak:ver1.0")
                .setStandard("urn:no:difi:digitalpost:xsd:fysisk::print")
                .setType("print"));
        sbd.getStandardBusinessDocumentHeader().getReceiver().clear();
        NextMoveOutMessage message = new NextMoveOutMessage(sbd.getConversationId(), sbd.getMessageId(),
                sbd.getProcess(), null, "910077473", ServiceIdentifier.DPI, sbd);
        assertThat(message.getReceiver()).isNull();
        given(objectMapper.readValue(PAYLOAD, NextMoveOutMessage.class)).willReturn(message);

        handler.handleDlqMessage(PAYLOAD);

        verify(messageService).deleteMessage(message.getMessageId());
        verify(conversationService).registerStatus(message.getMessageId(), ReceiptStatus.FEIL,
                "Request without receiver failed delivery over DPI - Moved to DLQ");
    }

    @Test
    void failureWhileLoggingDoesNotPreventCleanup() {
        NextMoveOutMessage message = mock(NextMoveOutMessage.class);
        given(message.getMessageId()).willReturn(MESSAGE_ID);
        given(message.getConversationId()).willThrow(new IllegalStateException("broken message"));
        given(objectMapper.readValue(PAYLOAD, NextMoveOutMessage.class)).willReturn(message);

        handler.handleDlqMessage(PAYLOAD);

        verify(messageService).deleteMessage(MESSAGE_ID);
        verify(conversationService).registerStatus(eq(MESSAGE_ID), eq(ReceiptStatus.FEIL), anyString());
    }
}
