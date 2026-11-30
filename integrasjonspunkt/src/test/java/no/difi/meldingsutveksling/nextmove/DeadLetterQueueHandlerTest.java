package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.domain.ICD;
import no.difi.meldingsutveksling.domain.Iso6523;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageService;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.meldingsutveksling.status.MessageStatusFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class DeadLetterQueueHandlerTest {

    private static final byte[] PAYLOAD = "{}".getBytes();
    private static final String MESSAGE_ID = "c5a5a8b0-1b6a-4d6e-9d3f-2f0e6f1a1b2c";

    @Mock private ConversationService conversationService;
    @Mock private ObjectMapper objectMapper;
    @Mock private MessageStatusFactory messageStatusFactory;
    @Mock private DocumentConverter documentConverter;
    @Mock private NextMoveMessageService messageService;

    @InjectMocks private DeadLetterQueueHandler handler;

    /**
     * DPI print messages have no receiver in the SBD header. Logging such a message from the DLQ used to fail with a
     * NullPointerException, so the message was never deleted and was redelivered from the DLQ over and over.
     */
    @Test
    void outgoingMessageWithoutReceiverIsDeletedAndMarkedAsFailed() {
        NextMoveOutMessage message = mock(NextMoveOutMessage.class);
        StandardBusinessDocument sbd = mock(StandardBusinessDocument.class);
        Iso6523 sender = Iso6523.of(ICD.NO_ORG, "910077473");
        given(message.getMessageId()).willReturn(MESSAGE_ID);
        given(message.getServiceIdentifier()).willReturn(ServiceIdentifier.DPI);
        given(message.getSbd()).willReturn(sbd);
        given(message.getSender()).willReturn(sender);
        given(message.getReceiver()).willReturn(null);
        given(objectMapper.readValue(PAYLOAD, NextMoveOutMessage.class)).willReturn(message);
        given(documentConverter.unmarshallFrom(PAYLOAD)).willThrow(new NextMoveRuntimeException("Not an SBD"));

        handler.handleDlqMessage(PAYLOAD);

        verify(messageService).deleteMessage(MESSAGE_ID);
        verify(conversationService).registerStatus(eq(MESSAGE_ID), eq(ReceiptStatus.FEIL), anyString());
    }
}
