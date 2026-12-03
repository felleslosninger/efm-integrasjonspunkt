package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.QueueInterruptException;
import no.difi.meldingsutveksling.altinnv3.dpv.AltinnDPVService;
import no.difi.meldingsutveksling.altinnv3.dpv.CorrespondenceApiException;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.status.Conversation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(MockitoExtension.class)
public class DpvConversationStrategyImplTest {

    @InjectMocks
    private DpvConversationStrategyImpl target;

    @Mock
    private ConversationService conversationService;

    @Mock
    private AltinnDPVService altinnService;

    /**
     * Altinn avviser selve meldingen. Et nytt forsøk vil feile på samme måte, så køen avbrytes og meldingen får
     * status FEIL med en gang.
     */
    @ParameterizedTest
    @ValueSource(ints = {400, 413, 415, 422})
    public void send_throwsQueueInterruptException_whenAltinnRejectsTheMessage(int status) {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DIGITAL_DPV_MESSAGE;
        CorrespondenceApiException clientError = new CorrespondenceApiException("Rejected", HttpStatusCode.valueOf(status));

        Mockito.when(altinnService.send(message)).thenThrow(clientError);

        QueueInterruptException exception = assertThrows(QueueInterruptException.class, () -> target.send(message));

        assertEquals("Rejected", exception.getMessage());
        Mockito.verifyNoInteractions(conversationService);
    }

    /**
     * Feilkode fra Altinn som gjelder innholdet i meldingen (1037 MessageTitleTooLong).
     */
    @Test
    public void send_throwsQueueInterruptException_whenAltinnRejectsTheMessageWithContentErrorCode() {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DIGITAL_DPV_MESSAGE;
        CorrespondenceApiException clientError = new CorrespondenceApiException("Title too long", HttpStatus.BAD_REQUEST, 1037);

        Mockito.when(altinnService.send(message)).thenThrow(clientError);

        assertThrows(QueueInterruptException.class, () -> target.send(message));
        Mockito.verifyNoInteractions(conversationService);
    }

    /**
     * Altinn svarer 400 også når oppsettet av ressurs, avsender eller mottaker er feil (f.eks. 1036 ressurs finnes
     * ikke i ressursregisteret, 1072 ikke i tilgangslisten, 4009 feil ressurstype). Det kan rettes uten å endre
     * meldingen, så meldingen forsøkes sendt på nytt.
     */
    @ParameterizedTest
    @ValueSource(ints = {1036, 1044, 1060, 1061, 1068, 1070, 1072, 4002, 4003, 4009, 4010})
    public void send_rethrowsForRetry_whenAltinnRespondsBadRequestWithConfigurationErrorCode(int errorCode) {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DIGITAL_DPV_MESSAGE;
        CorrespondenceApiException error = new CorrespondenceApiException("Configuration error", HttpStatus.BAD_REQUEST, errorCode);

        Mockito.when(altinnService.send(message)).thenThrow(error);

        CorrespondenceApiException exception = assertThrows(CorrespondenceApiException.class, () -> target.send(message));

        assertSame(error, exception);
        Mockito.verifyNoInteractions(conversationService);
    }

    /**
     * Feil som kan rettes uten å endre meldingen (bl.a. utløpt eller feil token/scope, feil URL, rate limiting og
     * serverfeil) skal ikke avbryte køen, slik at meldingen forsøkes sendt på nytt.
     */
    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404, 408, 429, 500, 502, 503, 504})
    public void send_rethrowsForRetry_whenAltinnErrorIsNotPermanent(int status) {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DIGITAL_DPV_MESSAGE;
        CorrespondenceApiException error = new CorrespondenceApiException("Error", HttpStatusCode.valueOf(status));

        Mockito.when(altinnService.send(message)).thenThrow(error);

        CorrespondenceApiException exception = assertThrows(CorrespondenceApiException.class, () -> target.send(message));

        assertSame(error, exception);
        Mockito.verifyNoInteractions(conversationService);
    }

    @Test
    public void send_rethrowsForRetry_whenAltinnErrorHasNoStatus() {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DIGITAL_DPV_MESSAGE;
        CorrespondenceApiException error = new CorrespondenceApiException("Error when sending message to Altinn, response was null");

        Mockito.when(altinnService.send(message)).thenThrow(error);

        CorrespondenceApiException exception = assertThrows(CorrespondenceApiException.class, () -> target.send(message));

        assertSame(error, exception);
        Mockito.verifyNoInteractions(conversationService);
    }

    @Test
    public void send_setsExternalSystemReference_whenConflictResolvedViaSendersReferenceLookup() {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DIGITAL_DPV_MESSAGE;
        CorrespondenceApiException conflict = new CorrespondenceApiException("Conflict", HttpStatus.CONFLICT);
        UUID existingCorrespondenceId = UUID.randomUUID();
        Conversation conversation = new Conversation();

        Mockito.when(altinnService.send(message)).thenThrow(conflict);
        Mockito.when(altinnService.findExistingCorrespondenceId(message.getMessageId())).thenReturn(Optional.of(existingCorrespondenceId));
        Mockito.when(conversationService.findConversation(message.getMessageId())).thenReturn(Optional.of(conversation));

        assertDoesNotThrow(() -> target.send(message));

        assertEquals(existingCorrespondenceId.toString(), conversation.getExternalSystemReference());
        Mockito.verify(conversationService).save(conversation);
    }

    @Test
    public void send_disablesPolling_whenSendersReferenceLookupFindsNoCorrespondence() {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DIGITAL_DPV_MESSAGE;
        CorrespondenceApiException conflict = new CorrespondenceApiException("Conflict", HttpStatus.CONFLICT);
        Conversation conversation = new Conversation();

        Mockito.when(altinnService.send(message)).thenThrow(conflict);
        Mockito.when(altinnService.findExistingCorrespondenceId(message.getMessageId())).thenReturn(Optional.empty());
        Mockito.when(conversationService.findConversation(message.getMessageId())).thenReturn(Optional.of(conversation));

        assertDoesNotThrow(() -> target.send(message));

        assertFalse(conversation.isPollable());
        assertTrue(conversation.isFinished());
        Mockito.verify(conversationService).save(conversation);
    }

    @Test
    public void send_disablesPolling_whenSendersReferenceLookupThrows() {
        NextMoveOutMessage message = StandardBusinessDocumentTestData.DIGITAL_DPV_MESSAGE;
        CorrespondenceApiException conflict = new CorrespondenceApiException("Conflict", HttpStatus.CONFLICT);
        Conversation conversation = new Conversation();

        Mockito.when(altinnService.send(message)).thenThrow(conflict);
        Mockito.when(altinnService.findExistingCorrespondenceId(message.getMessageId())).thenThrow(new RuntimeException("lookup boom"));
        Mockito.when(conversationService.findConversation(message.getMessageId())).thenReturn(Optional.of(conversation));

        assertDoesNotThrow(() -> target.send(message));

        assertFalse(conversation.isPollable());
        assertTrue(conversation.isFinished());
        Mockito.verify(conversationService).save(conversation);
    }

}
