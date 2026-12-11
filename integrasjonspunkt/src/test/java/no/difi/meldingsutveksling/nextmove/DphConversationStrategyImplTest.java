package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.domain.NhnIdentifier;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.dph.DphService;
import no.difi.meldingsutveksling.dph.client.DphClientService;
import no.difi.meldingsutveksling.dph.client.DphException;
import no.difi.meldingsutveksling.dph.client.internal.DphParcelService;
import no.difi.meldingsutveksling.logging.Audit;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.Marker;
import org.springframework.http.HttpHeaders;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Mocks {@link Audit} with a thread-local static mock, since log output can not be captured reliably while test
 * classes run concurrently.
 */
@ExtendWith(MockitoExtension.class)
class DphConversationStrategyImplTest {

    @Mock private DphService dphService;
    @Mock private DphClientService dphClientService;
    @Mock private DphParcelService dphParcelService;
    @Mock private ConversationService conversationService;
    @Mock private NextMoveMessageService nextMoveMessageService;

    private DphConversationStrategyImpl target;
    private NextMoveOutMessage message;

    @BeforeEach
    void before() {
        target = new DphConversationStrategyImpl(dphService, dphClientService, dphParcelService, conversationService, nextMoveMessageService);
        StandardBusinessDocument sbd = StandardBusinessDocumentTestData.createSbd(StandardBusinessDocumentTestData.ARKIVMELDING_MESSAGE_DATA);
        sbd.setSenderIdentifier(NhnIdentifier.herId(1111));
        sbd.setReceiverIdentifier(NhnIdentifier.herId(2222));
        message = NextMoveOutMessage.of(sbd, ServiceIdentifier.DPH);
    }

    @Test
    void transientErrorIsAuditLoggedAsWarningWithoutStackTrace() {
        when(dphClientService.sendBusinessDocument(any(), any())).thenThrow(errorResponse(503, "Service Unavailable"));

        try (MockedStatic<Audit> audit = mockStatic(Audit.class)) {
            assertThatThrownBy(() -> target.send(message)).isInstanceOf(DphException.class);

            audit.verify(() -> Audit.warn(
                eq("Error sending message with messageId=%s to Norsk Helsenett: ".formatted(message.getMessageId())
                    + "org.springframework.web.reactive.function.client.WebClientResponseException$ServiceUnavailable: "
                    + "503 Service Unavailable"),
                any()));
            audit.verifyNoMoreInteractions();
        }
    }

    @Test
    void otherErrorIsAuditLoggedAsErrorWithStackTrace() {
        DphException badRequest = errorResponse(400, "Bad Request");
        when(dphClientService.sendBusinessDocument(any(), any())).thenThrow(badRequest);

        try (MockedStatic<Audit> audit = mockStatic(Audit.class)) {
            assertThatThrownBy(() -> target.send(message)).isSameAs(badRequest);

            audit.verify(() -> Audit.error(
                eq("Error sending message with messageId=%s to Norsk Helsenett".formatted(message.getMessageId())),
                any(Marker.class),
                same(badRequest)));
            audit.verifyNoMoreInteractions();
        }
    }

    /**
     * The exception DphClientErrorHandlerImpl gives for an error response without ApiError body.
     */
    private static DphException errorResponse(int status, String reason) {
        WebClientResponseException response = WebClientResponseException.create(status, reason, HttpHeaders.EMPTY, new byte[0], null);
        return new DphException("1", response.getMessage(), status, response);
    }
}
