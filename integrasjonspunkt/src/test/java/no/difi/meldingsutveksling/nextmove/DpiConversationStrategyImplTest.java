package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.dpi.MeldingsformidlerClient;
import no.difi.meldingsutveksling.dpi.MeldingsformidlerException;
import no.difi.meldingsutveksling.dpi.client.Blame;
import no.difi.meldingsutveksling.dpi.client.DpiException;
import no.difi.meldingsutveksling.logging.Audit;
import no.difi.meldingsutveksling.serviceregistry.ServiceRegistryLookup;
import no.difi.move.common.io.pipe.PromiseMaker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.Marker;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;

/**
 * Mocks {@link Audit} with a thread-local static mock, since log output can not be captured reliably while test
 * classes run concurrently. The promise runs on the test thread, so the static mock applies there.
 */
@ExtendWith(MockitoExtension.class)
class DpiConversationStrategyImplTest {

    @Mock private ServiceRegistryLookup sr;
    @Mock private MeldingsformidlerRequestFactory meldingsformidlerRequestFactory;
    @Mock private MeldingsformidlerClient meldingsformidlerClient;
    @Mock private ConversationService conversationService;
    @Mock private PrintService printService;
    @Mock private ObjectProvider<TransactionTemplate> transactionTemplateProvider;
    @Mock private TransactionTemplate transactionTemplate;
    @Mock private TransactionStatus transactionStatus;

    private DpiConversationStrategyImpl target;
    private final NextMoveOutMessage message = NextMoveOutMessage.of(
        StandardBusinessDocumentTestData.createSbd(StandardBusinessDocumentTestData.ARKIVMELDING_MESSAGE_DATA), ServiceIdentifier.DPI);

    @BeforeEach
    void before() {
        lenient().when(transactionTemplateProvider.getIfAvailable()).thenReturn(transactionTemplate);
        lenient().when(transactionTemplate.execute(any()))
            .thenAnswer(invocation -> invocation.<TransactionCallback<Object>>getArgument(0).doInTransaction(transactionStatus));
        target = new DpiConversationStrategyImpl(sr, meldingsformidlerRequestFactory, meldingsformidlerClient,
            conversationService, printService, new PromiseMaker(Runnable::run, transactionTemplateProvider));
    }

    /**
     * Corner 2 answers 5xx with a response body over several lines, see DpiClientErrorHandlerImpl.
     */
    @Test
    void transientErrorIsAuditLoggedAsWarningOnOneLine() throws Exception {
        doThrow(new MeldingsformidlerException("Send DPI message failed!",
            new DpiException("503 Service Unavailable from POST https://corner2.example/api/v2/dpi/messages/out:%n{%n  \"error\": \"Unavailable\"%n}".formatted(),
                Blame.SERVER)))
            .when(meldingsformidlerClient).sendMelding(any());

        try (MockedStatic<Audit> audit = mockStatic(Audit.class)) {
            assertThatThrownBy(() -> target.send(message)).isInstanceOf(NextMoveException.class);

            audit.verify(() -> Audit.warn(
                eq("Failed to send message to DPI: no.difi.meldingsutveksling.dpi.client.DpiException: "
                    + "503 Service Unavailable from POST https://corner2.example/api/v2/dpi/messages/out: { \"error\": \"Unavailable\" }"),
                any()));
            audit.verifyNoMoreInteractions();
        }
    }

    @Test
    void otherErrorIsAuditLoggedAsErrorWithStackTrace() throws Exception {
        MeldingsformidlerException badRequest = new MeldingsformidlerException("Send DPI message failed!",
            new DpiException("400 Bad Request", Blame.CLIENT));
        doThrow(badRequest).when(meldingsformidlerClient).sendMelding(any());

        try (MockedStatic<Audit> audit = mockStatic(Audit.class)) {
            assertThatThrownBy(() -> target.send(message)).isInstanceOf(NextMoveException.class);

            audit.verify(() -> Audit.error(eq("Failed to send message to DPI"), any(Marker.class), same(badRequest)));
            audit.verifyNoMoreInteractions();
        }
    }
}
