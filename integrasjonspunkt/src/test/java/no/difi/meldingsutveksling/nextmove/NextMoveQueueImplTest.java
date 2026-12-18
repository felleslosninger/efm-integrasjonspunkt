package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.altinnv3.dpo.MessageChannelRepository;
import no.difi.meldingsutveksling.api.ConversationService;
import no.difi.meldingsutveksling.api.MessagePersister;
import no.difi.meldingsutveksling.api.NextMoveQueue.EnqueueResult;
import no.difi.meldingsutveksling.domain.MeldingsUtvekslingRuntimeException;
import no.difi.meldingsutveksling.domain.sbdh.SBDService;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageInRepository;
import no.difi.meldingsutveksling.receipt.ReceiptStatus;
import no.difi.move.common.io.pipe.PipeResource;
import no.difi.move.common.io.pipe.Plumber;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.dao.DataAccessResourceFailureException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class NextMoveQueueImplTest {

    private static final String MESSAGE_ID = "c4b0f4a6-0a3b-4d3c-9f0e-2a1b7c9d8e01";
    /**
     * More than a pipe holds (32 KiB), so the thread writing it waits for a reader
     */
    private static final int MORE_THAN_A_PIPE_HOLDS = 100 * 1024;

    @Mock
    private NextMoveMessageInRepository messageRepo;
    @Mock
    private ConversationService conversationService;
    @Mock
    private SBDService sbdService;
    @Mock
    private MessagePersister messagePersister;
    @Mock
    private TimeToLiveHelper timeToLiveHelper;
    @Mock
    private ResponseStatusSender statusSender;
    @Mock
    private MessageChannelRepository messageChannelRepository;

    /**
     * Runs the thread writing the ASiC, as SvarInn's threads do, with a reject of its own: the caller's
     */
    private final ExecutorService asicExecutor = Executors.newCachedThreadPool();
    private final List<Throwable> rejectedByAsicWriter = new CopyOnWriteArrayList<>();

    private NextMoveQueueImpl target;
    private StandardBusinessDocument sbd;

    @BeforeEach
    void setUp() {
        target = new NextMoveQueueImpl(messageRepo, conversationService, sbdService, messagePersister,
            timeToLiveHelper, statusSender, messageChannelRepository);
        sbd = mock(StandardBusinessDocument.class);
        lenient().when(sbd.getMessageId()).thenReturn(MESSAGE_ID);
        lenient().when(sbd.getType()).thenReturn("arkivmelding");
        lenient().when(sbd.getAny()).thenReturn(new ArkivmeldingMessage());
    }

    @AfterEach
    void shutDown() {
        asicExecutor.shutdownNow();
    }

    @Test
    void duplicate_is_discarded_and_its_asic_is_read_to_the_end_without_being_written() throws Exception {
        when(messageRepo.findByMessageId(MESSAGE_ID)).thenReturn(Optional.of(mock(NextMoveInMessage.class)));
        ByteArrayInputStream asic = new ByteArrayInputStream(new byte[100_000]);

        EnqueueResult result = target.enqueueIncomingMessage(sbd, ServiceIdentifier.DPF, new InputStreamResource(asic));

        assertThat(result).isEqualTo(EnqueueResult.DUPLICATE);
        assertThat(asic.available()).isZero();
        verify(messagePersister, never()).write(anyString(), anyString(), any(Resource.class));
        verify(messageRepo, never()).save(any());
    }

    @Test
    void expired_message_is_not_enqueued_and_its_asic_is_read_to_the_end() {
        when(sbdService.isExpired(sbd)).thenReturn(true);
        ByteArrayInputStream asic = new ByteArrayInputStream(new byte[100_000]);

        EnqueueResult result = target.enqueueIncomingMessage(sbd, ServiceIdentifier.DPF, new InputStreamResource(asic));

        assertThat(result).isEqualTo(EnqueueResult.EXPIRED);
        assertThat(asic.available()).isZero();
        verify(messageRepo, never()).save(any());
    }

    @Test
    void expired_message_is_not_enqueued_even_if_its_asic_cannot_be_read() throws Exception {
        when(sbdService.isExpired(sbd)).thenReturn(true);
        Resource asic = mock(Resource.class);
        when(asic.getInputStream()).thenThrow(new IllegalStateException("Decryption failed"));

        EnqueueResult result = target.enqueueIncomingMessage(sbd, ServiceIdentifier.DPO, asic);

        assertThat(result).isEqualTo(EnqueueResult.EXPIRED);
    }

    @Test
    void status_is_registered_on_its_conversation_and_not_enqueued() {
        when(sbd.getType()).thenReturn("status");
        when(sbd.getAny()).thenReturn(new StatusMessage(ReceiptStatus.LEVERT));

        EnqueueResult result = target.enqueueIncomingMessage(sbd, ServiceIdentifier.DPO);

        assertThat(result).isEqualTo(EnqueueResult.STATUS);
        verify(conversationService).registerStatus(MESSAGE_ID, ReceiptStatus.LEVERT);
        verify(messageRepo, never()).save(any());
    }

    enum FailureBeforeTheAsicIsWritten {
        PAYLOAD_OF_UNKNOWN_TYPE,
        CHECKING_EXPIRY,
        REGISTERING_EXPIRY,
        REGISTERING_STATUS,
        STATUS_WITH_ANOTHER_PAYLOAD,
        LOOKING_FOR_DUPLICATE
    }

    /**
     * The ASiC may be streamed while it is created, as the encrypted ASiC from Fiks SvarInn is. The thread writing it
     * waits for a reader when it has written more than the pipe holds, so it must be read to the end also when
     * enqueueing fails before it is written. It is read to the end and not just closed, since the thread writing it
     * would then reject "Pipe closed" to the caller's promise before the failure of enqueueing it.
     */
    @ParameterizedTest
    @EnumSource
    void the_thread_writing_the_asic_is_not_left_waiting_when_enqueueing_fails_before_it_is_written(
        FailureBeforeTheAsicIsWritten failureBeforeTheAsicIsWritten) throws Exception {
        RuntimeException failure = new DataAccessResourceFailureException("Database unavailable");
        switch (failureBeforeTheAsicIsWritten) {
            case PAYLOAD_OF_UNKNOWN_TYPE -> when(sbd.getAny()).thenReturn("Not a business message");
            case CHECKING_EXPIRY -> when(sbdService.isExpired(sbd)).thenThrow(failure);
            case REGISTERING_EXPIRY -> {
                when(sbdService.isExpired(sbd)).thenReturn(true);
                doThrow(failure).when(timeToLiveHelper)
                    .registerErrorStatusAndMessage(sbd, ServiceIdentifier.DPF, ConversationDirection.INCOMING);
            }
            case REGISTERING_STATUS -> {
                when(sbd.getType()).thenReturn("status");
                when(sbd.getAny()).thenReturn(new StatusMessage(ReceiptStatus.LEVERT));
                doThrow(failure).when(conversationService).registerStatus(MESSAGE_ID, ReceiptStatus.LEVERT);
            }
            case STATUS_WITH_ANOTHER_PAYLOAD -> when(sbd.getType()).thenReturn("status");
            case LOOKING_FOR_DUPLICATE -> when(messageRepo.findByMessageId(MESSAGE_ID)).thenThrow(failure);
        }

        Throwable thrown = catchThrowable(() ->
            target.enqueueIncomingMessage(sbd, ServiceIdentifier.DPF, streamedAsic(MORE_THAN_A_PIPE_HOLDS, null)));

        switch (failureBeforeTheAsicIsWritten) {
            case PAYLOAD_OF_UNKNOWN_TYPE -> assertThat(thrown).isInstanceOf(MeldingsUtvekslingRuntimeException.class)
                .hasMessage("SBD payload not of a known type");
            case STATUS_WITH_ANOTHER_PAYLOAD -> assertThat(thrown).isInstanceOf(ClassCastException.class);
            default -> assertThat(thrown).isSameAs(failure);
        }
        assertThat(thrown.getSuppressed()).isEmpty();
        assertThreadWritingTheAsicHasFinished();
        // Read to the end, not closed: closing would make it reject "Pipe closed" to the caller's promise, which could
        // then report that and not the failure of enqueueing
        assertThat(rejectedByAsicWriter).isEmpty();
        verify(messagePersister, never()).write(anyString(), anyString(), any(Resource.class));
        verify(messageRepo, never()).save(any());
    }

    @Test
    void a_failure_reading_the_asic_to_the_end_is_suppressed_by_the_failure_of_enqueueing() throws Exception {
        RuntimeException failure = new DataAccessResourceFailureException("Database unavailable");
        when(messageRepo.findByMessageId(MESSAGE_ID)).thenThrow(failure);
        IOException brokenDownload = new IOException("Download from SvarInn broken");

        Throwable thrown = catchThrowable(() ->
            target.enqueueIncomingMessage(sbd, ServiceIdentifier.DPF, streamedAsic(MORE_THAN_A_PIPE_HOLDS, brokenDownload)));

        assertThat(thrown).isSameAs(failure);
        assertThat(thrown.getSuppressed()).singleElement()
            .isInstanceOf(IOException.class)
            .satisfies(suppressed -> assertThat(suppressed).hasRootCause(brokenDownload));
        assertThreadWritingTheAsicHasFinished();
        // The thread writing it gives its own failure to its own reject
        assertThat(rejectedByAsicWriter).singleElement()
            .satisfies(rejected -> assertThat(rejected).hasRootCause(brokenDownload));
    }

    @Test
    void a_failure_opening_the_asic_is_suppressed_by_the_failure_of_enqueueing() throws Exception {
        RuntimeException failure = new DataAccessResourceFailureException("Database unavailable");
        when(messageRepo.findByMessageId(MESSAGE_ID)).thenThrow(failure);
        Resource asic = mock(Resource.class);
        IllegalStateException decryptionFailed = new IllegalStateException("Decryption failed");
        when(asic.getInputStream()).thenThrow(decryptionFailed);

        Throwable thrown = catchThrowable(() -> target.enqueueIncomingMessage(sbd, ServiceIdentifier.DPO, asic));

        assertThat(thrown).isSameAs(failure);
        assertThat(thrown.getSuppressed()).containsExactly(decryptionFailed);
    }

    /**
     * Written in another thread while it is read, as the encrypted ASiC from SvarInn is
     */
    private Resource streamedAsic(int size, IOException failureAtTheEnd) {
        Plumber asicPlumber = new Plumber(new TaskExecutorAdapter(asicExecutor));
        return new PipeResource(asicPlumber.pipe("Creating ASiC", inlet -> {
            try {
                inlet.write(new byte[size]);
                if (failureAtTheEnd != null) {
                    throw failureAtTheEnd;
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, rejectedByAsicWriter::add), "ASiC");
    }

    private void assertThreadWritingTheAsicHasFinished() throws InterruptedException {
        asicExecutor.shutdown();
        assertThat(asicExecutor.awaitTermination(10, TimeUnit.SECONDS))
            .as("The thread writing the ASiC has finished")
            .isTrue();
    }
}
