package no.difi.meldingsutveksling.nextmove;

import no.difi.meldingsutveksling.NextMoveConsts;
import no.difi.meldingsutveksling.ServiceIdentifier;
import no.difi.meldingsutveksling.api.NextMoveQueue;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.meldingsutveksling.fiks.svarinn.SvarInnPackage;
import no.difi.meldingsutveksling.ks.svarinn.Forsendelse;
import no.difi.meldingsutveksling.ks.svarinn.SvarInnService;
import no.difi.meldingsutveksling.nextmove.v2.NextMoveMessageService;
import no.difi.meldingsutveksling.services.Adresseregister;
import no.difi.move.common.cert.KeystoreHelper;
import no.difi.move.common.config.KeystoreProperties;
import no.difi.move.common.dokumentpakking.CreateAsice;
import no.difi.move.common.dokumentpakking.CreateCMSDocument;
import no.difi.move.common.dokumentpakking.CreateCMSEncryptedAsice;
import no.difi.move.common.dokumentpakking.domain.Document;
import no.difi.move.common.io.pipe.Plumber;
import no.difi.move.common.io.pipe.PromiseMaker;
import no.difi.move.common.io.pipe.PromiseRuntimeException;
import no.difi.move.common.io.pipe.Reject;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.Security;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The forwarder with the real pipelines that create the encrypted ASiC (CreateAsice and CreateCMSDocument, each writing
 * a pipe in a thread of its own) and a real PromiseMaker with a transaction, where the other tests have a single writer.
 * Only the download from SvarInn is a stand-in: an attachment that is produced while it is read, and fails as the real
 * download does once it is closed.
 */
// Reading a pipe can wait forever when something is wrong
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SvarInnRealAsicPipelineTest {

    /**
     * So much that reading it all would show that the download was not stopped before the ASiC was read to the end
     */
    private static final long LARGE_FORSENDELSE = 64L * 1024 * 1024;
    private static final int CHUNK = 8 * 1024;
    private static final int PART_OF_THE_ASIC = 1024 * 1024;

    private final KeystoreHelper keystoreHelper = new KeystoreHelper(keystoreProperties());
    // The threads of the pipelines
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final SimpleTransactionStatus transaction = new SimpleTransactionStatus();
    private final SvarInnNextMoveConverter converter = mock(SvarInnNextMoveConverter.class);
    private final SvarInnService svarInnService = mock(SvarInnService.class);
    private final NextMoveQueue nextMoveQueue = mock(NextMoveQueue.class);
    private final Forsendelse forsendelse = new Forsendelse().setId("forsendelse-id");
    private final AtomicLong downloaded = new AtomicLong();
    private final AtomicBoolean downloadClosed = new AtomicBoolean();

    private AsicHandlerImpl asicHandler;
    private SvarInnNextMoveForwarder target;

    @BeforeAll
    static void addBouncyCastle() {
        // As DokumentpakkingAutoConfig does
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    @BeforeEach
    void setUp() {
        Plumber plumber = new Plumber(executor::execute);
        CreateCMSEncryptedAsice createCMSEncryptedAsice = new CreateCMSEncryptedAsice(mock(PromiseMaker.class),
            new CreateAsice(plumber), new CreateCMSDocument(plumber));
        // No manifest: CreateAsice leaves it out
        asicHandler = new AsicHandlerImpl(keystoreHelper, mock(Adresseregister.class), createCMSEncryptedAsice,
            mock(ManifestFactory.class), mock(NextMoveMessageService.class));

        when(transactionManager.getTransaction(any())).thenReturn(transaction);
        @SuppressWarnings("unchecked")
        ObjectProvider<TransactionTemplate> transactionTemplateProvider = mock(ObjectProvider.class);
        when(transactionTemplateProvider.getIfAvailable()).thenReturn(new TransactionTemplate(transactionManager));
        target = new SvarInnNextMoveForwarder(converter, svarInnService, nextMoveQueue,
            new PromiseMaker(new SyncTaskExecutor(), transactionTemplateProvider));
        when(converter.convert(eq(forsendelse), any())).thenAnswer(invocation -> svarInnPackage(invocation.getArgument(1)));
    }

    @AfterEach
    void shutdown() {
        executor.shutdownNow();
    }

    @Test
    void accept_QueueReadsTheWholeAsic_IsCommittedAndConfirmed() throws Exception {
        when(nextMoveQueue.enqueueIncomingMessage(any(), eq(ServiceIdentifier.DPF), any())).thenAnswer(invocation -> {
            try (InputStream asic = invocation.getArgument(2, Resource.class).getInputStream()) {
                asic.transferTo(OutputStream.nullOutputStream());
            }
            return NextMoveQueue.EnqueueResult.ENQUEUED;
        });

        target.accept(forsendelse);

        assertThat(downloaded.get()).isEqualTo(LARGE_FORSENDELSE);
        assertThePipelinesHaveFinished();
        verify(transactionManager).commit(transaction);
        assertThat(transaction.isRollbackOnly()).isFalse();
        verify(svarInnService).confirmMessage(forsendelse);
    }

    enum QueueFailure {
        BEFORE_THE_ASIC_IS_OPENED,
        AFTER_PART_OF_THE_ASIC_IS_READ,
        AFTER_PART_OF_THE_ASIC_IS_READ_AND_IT_IS_CLOSED
    }

    @ParameterizedTest
    @EnumSource
    void accept_QueueFailure_PipelinesFinishTheDownloadStopsAndTheQueueFailureIsReportedAndRolledBack(
        QueueFailure queueFailure) throws Exception {
        RuntimeException failure = new CannotCreateTransactionException("Could not open JPA EntityManager for transaction",
            new DataAccessResourceFailureException("Database unavailable"));
        when(nextMoveQueue.enqueueIncomingMessage(any(), eq(ServiceIdentifier.DPF), any())).thenAnswer(invocation -> {
            Resource asic = invocation.getArgument(2);
            switch (queueFailure) {
                case BEFORE_THE_ASIC_IS_OPENED -> waitUntilTheDownloadWaitsForAReader();
                case AFTER_PART_OF_THE_ASIC_IS_READ -> asic.getInputStream().readNBytes(PART_OF_THE_ASIC);
                case AFTER_PART_OF_THE_ASIC_IS_READ_AND_IT_IS_CLOSED -> {
                    try (InputStream inputStream = asic.getInputStream()) {
                        inputStream.readNBytes(PART_OF_THE_ASIC);
                    }
                }
            }
            throw failure;
        });

        var thrown = assertThrows(PromiseRuntimeException.class, () -> target.accept(forsendelse));

        assertSame(failure, thrown.getCause());
        assertThePipelinesHaveFinished();
        assertThat(downloadClosed).isTrue();
        assertThat(downloaded.get()).isLessThan(LARGE_FORSENDELSE);
        verify(transactionManager).rollback(transaction);
        verify(transactionManager, never()).commit(any());
        verify(svarInnService, never()).confirmMessage(any());
    }

    /**
     * As SvarInnNextMoveConverter creates it, with the download stood in for
     */
    private SvarInnPackage svarInnPackage(Reject reject) {
        NextMoveMessage message = mock(NextMoveMessage.class);
        when(message.getServiceIdentifier()).thenReturn(ServiceIdentifier.DPF);
        Document arkivmelding = Document.builder()
            .filename(NextMoveConsts.ARKIVMELDING_FILE)
            .mimeType("application/xml")
            .resource(new ByteArrayResource("<arkivmelding/>".getBytes(UTF_8)))
            .build();
        Stream<Document> attachments = Stream.of(Document.builder()
                .filename("vedlegg.pdf")
                .mimeType("application/pdf")
                .resource(new InputStreamResource(download()))
                .build())
            .onClose(() -> downloadClosed.set(true));
        Resource asic = asicHandler.createCmsEncryptedAsice(message, arkivmelding, attachments,
            keystoreHelper.getX509Certificate(), reject);
        return new SvarInnPackage(mock(StandardBusinessDocument.class), asic, attachments::close);
    }

    /**
     * Random, so the ASiC cannot compress it. Once closed, it fails the next time it is read, as the real download does.
     */
    private InputStream download() {
        Random random = new Random(42);
        return new InputStream() {
            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (downloadClosed.get()) {
                    throw new IOException("Pipe closed (reading the download)");
                }
                long left = LARGE_FORSENDELSE - downloaded.get();
                if (left <= 0) {
                    return -1;
                }
                int n = (int) Math.min(Math.min(len, CHUNK), left);
                byte[] chunk = new byte[n];
                random.nextBytes(chunk);
                System.arraycopy(chunk, 0, b, off, n);
                downloaded.addAndGet(n);
                return n;
            }
        };
    }

    /**
     * Until the pipes are full and nothing more is downloaded
     */
    private void waitUntilTheDownloadWaitsForAReader() throws InterruptedException {
        long last = -1;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Thread.sleep(300);
            long now = downloaded.get();
            if (now > 0 && now == last) {
                return;
            }
            last = now;
        }
        throw new AssertionError("The download did not stop and wait for a reader");
    }

    private void assertThePipelinesHaveFinished() throws InterruptedException {
        executor.shutdown();
        assertThat(executor.awaitTermination(10, TimeUnit.SECONDS))
            .as("The threads creating the ASiC have finished")
            .isTrue();
    }

    private static KeystoreProperties keystoreProperties() {
        KeystoreProperties properties = new KeystoreProperties();
        properties.setLockProvider(false);
        properties.setAlias("910077473");
        properties.setPassword("changeit");
        // The keystore of the Cucumber tests
        properties.setPath(new ClassPathResource("/no/difi/meldingsutveksling/cucumber/cucumber.p12"));
        return properties;
    }
}
