package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.TmpFile;
import no.difi.meldingsutveksling.altinnv3.dpo.AltinnDPODownloadService;
import no.difi.meldingsutveksling.altinnv3.dpo.DownloadRequest;
import no.difi.meldingsutveksling.altinnv3.dpo.payload.AltinnPackage;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.api.NextMoveQueue;
import no.difi.meldingsutveksling.config.AltinnSystemUser;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.domain.PartnerIdentifier;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.noarkexchange.altinn.AltinnNextMoveMessageHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.dao.DataAccessResourceFailureException;

import java.io.ByteArrayInputStream;
import java.util.Set;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultDpoPollingTest {

    private static final AltinnSystemUser SYSTEM_USER = new AltinnSystemUser("0192:311780735", "systembruker");
    private static final UUID FILE_TRANSFER_ID = UUID.randomUUID();

    private final AltinnDPODownloadService downloadService = mock(AltinnDPODownloadService.class);
    private final NextMoveQueue nextMoveQueue = mock(NextMoveQueue.class);
    private final StandardBusinessDocument sbd = mock(StandardBusinessDocument.class);
    private TmpFile asicFile;
    private DefaultDpoPolling target;

    @BeforeEach
    void setUp() throws Exception {
        IntegrasjonspunktProperties properties = mock(IntegrasjonspunktProperties.class, RETURNS_DEEP_STUBS);
        when(properties.getDpo().getSystemUser()).thenReturn(SYSTEM_USER);
        when(properties.getDpo().getReportees()).thenReturn(Set.of());
        target = new DefaultDpoPolling(properties,
            new AltinnNextMoveMessageHandler(mock(ConversationService.class), nextMoveQueue), downloadService);
        target.init();

        asicFile = TmpFile.create(new ByteArrayInputStream(new byte[]{1, 2, 3}));
        AltinnPackage altinnPackage = mock(AltinnPackage.class);
        when(altinnPackage.getSbd()).thenReturn(sbd);
        when(altinnPackage.getAsic()).thenReturn(new FileSystemResource(asicFile.getFile()));
        when(altinnPackage.getTmpFile()).thenReturn(asicFile);
        when(sbd.getMessageId()).thenReturn(UUID.randomUUID().toString());
        when(sbd.getConversationId()).thenReturn(UUID.randomUUID().toString());
        when(sbd.getType()).thenReturn("arkivmelding");
        when(sbd.getSenderIdentifier()).thenReturn(PartnerIdentifier.parse("0192:910077473"));
        when(sbd.getReceiverIdentifier()).thenReturn(PartnerIdentifier.parse("0192:311780735"));
        when(sbd.getScope(any())).thenReturn(Optional.empty());
        when(downloadService.getAvailableFiles(SYSTEM_USER)).thenReturn(new UUID[]{FILE_TRANSFER_ID});
        when(downloadService.download(eq(SYSTEM_USER), any(DownloadRequest.class))).thenReturn(altinnPackage);
    }

    @AfterEach
    void tearDown() {
        if (asicFile.getFile().exists()) {
            asicFile.delete();
        }
    }

    enum Outcome {
        ENQUEUED,
        ENQUEUEING_FAILS,
        DISCARDED_FOR_AN_INVALID_UUID
    }

    @ParameterizedTest
    @EnumSource
    void poll_TheTemporaryAsicFileIsDeletedWhateverTheOutcome(Outcome outcome) {
        switch (outcome) {
            case ENQUEUED -> when(nextMoveQueue.enqueueIncomingMessage(eq(sbd), eq(ServiceIdentifier.DPO), any()))
                .thenAnswer(invocation -> {
                    // Not deleted before the asic is read
                    assertThat(invocation.getArgument(2, Resource.class).getContentAsByteArray())
                        .containsExactly(1, 2, 3);
                    return NextMoveQueue.EnqueueResult.ENQUEUED;
                });
            case ENQUEUEING_FAILS -> when(nextMoveQueue.enqueueIncomingMessage(eq(sbd), eq(ServiceIdentifier.DPO), any()))
                .thenThrow(new DataAccessResourceFailureException("Database unavailable"));
            case DISCARDED_FOR_AN_INVALID_UUID -> when(sbd.getMessageId()).thenReturn("not-a-uuid");
        }

        target.poll();

        assertThat(asicFile.getFile()).doesNotExist();
        if (outcome == Outcome.ENQUEUEING_FAILS) {
            // Downloaded again at the next poll
            verify(downloadService, never()).confirmDownload(any(), any());
        } else {
            verify(downloadService).confirmDownload(eq(SYSTEM_USER), any(DownloadRequest.class));
        }
    }
}
