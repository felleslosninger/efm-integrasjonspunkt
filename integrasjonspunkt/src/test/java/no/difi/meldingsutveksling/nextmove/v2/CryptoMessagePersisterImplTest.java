package no.difi.meldingsutveksling.nextmove.v2;

import com.google.common.base.Throwables;
import no.difi.meldingsutveksling.api.MessagePersister;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.move.common.cert.KeystoreHelper;
import no.difi.move.common.dokumentpakking.CreateCMSDocument;
import no.difi.move.common.dokumentpakking.DecryptCMSDocument;
import no.difi.move.common.io.pipe.PipeResource;
import no.difi.move.common.io.pipe.Plumber;
import no.difi.move.common.io.pipe.PromiseMaker;
import no.difi.move.common.io.pipe.PromiseRuntimeException;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.cms.CMSEnvelopedDataParser;
import org.bouncycastle.cms.RecipientInformation;
import org.bouncycastle.cms.jcajce.JceKeyTransEnvelopedRecipient;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Security;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static no.difi.meldingsutveksling.NextMoveConsts.ASIC_FILE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The ASiC given to write may be streamed while it is created, by a {@link PipeResource}. The thread
 * writing it waits for a reader when it has written more than the pipe holds, so it must be read to the end also when
 * encrypting it fails, or cannot be started, before it is read. It is read to the end and not just closed, since the
 * thread writing it would then reject "Pipe closed" to the caller's promise before the failure of encrypting it.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class CryptoMessagePersisterImplTest {

    private static final String MESSAGE_ID = "c3a6c4e5-2f0f-4b4b-9d55-0f6f1b0a9b11";
    /**
     * More than a pipe holds (32 KiB), so the thread writing it waits for a reader
     */
    private static final int MORE_THAN_A_PIPE_HOLDS = 100 * 1024;

    private static KeyPair keyPair;
    private static X509Certificate certificate;

    /**
     * Runs the thread writing the ASiC, with a reject of its own, as the caller's promise would have
     */
    private final ExecutorService asicExecutor = Executors.newCachedThreadPool();
    /**
     * Runs the persister's promise and the thread encrypting
     */
    private final ExecutorService persisterExecutor = Executors.newCachedThreadPool();
    private final List<Throwable> rejectedByAsicWriter = new CopyOnWriteArrayList<>();
    private final StoringMessagePersister delegate = new StoringMessagePersister();
    private final KeystoreHelper keystoreHelper = mock(KeystoreHelper.class);
    private final IntegrasjonspunktProperties props = new IntegrasjonspunktProperties();

    @BeforeAll
    static void createCertificate() throws Exception {
        Security.addProvider(new BouncyCastleProvider());
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keyPair = generator.generateKeyPair();
        X500Name name = new X500Name("CN=CryptoMessagePersisterImplTest");
        Instant now = Instant.now();
        certificate = new JcaX509CertificateConverter().getCertificate(new JcaX509v3CertificateBuilder(
            name, BigInteger.ONE, Date.from(now.minus(1, ChronoUnit.DAYS)), Date.from(now.plus(1, ChronoUnit.DAYS)),
            name, keyPair.getPublic())
            .build(new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate())));
    }

    @BeforeEach
    void setNextmoveProperties() {
        props.setNextmove(new IntegrasjonspunktProperties.NextMove());
    }

    @AfterEach
    void shutDown() {
        asicExecutor.shutdownNow();
        persisterExecutor.shutdownNow();
    }

    @Test
    void writesTheAsicEncrypted() throws Exception {
        when(keystoreHelper.getX509Certificate()).thenReturn(certificate);
        byte[] asic = randomBytes(MORE_THAN_A_PIPE_HOLDS);

        persister(new Plumber(new TaskExecutorAdapter(persisterExecutor)))
            .write(MESSAGE_ID, ASIC_FILE, streamedAsic(asic, null));

        assertThat(decrypt(delegate.stored.get())).isEqualTo(asic);
        assertThreadsHaveFinished();
        assertThat(rejectedByAsicWriter).isEmpty();
    }

    @ParameterizedTest(name = "applyZipHeaderPatch={0}")
    @ValueSource(booleans = {false, true})
    void theThreadWritingTheAsicIsNotLeftWaitingWhenEncryptingFailsBeforeItReads(boolean applyZipHeaderPatch)
        throws Exception {
        props.getNextmove().setApplyZipHeaderPatch(applyZipHeaderPatch);
        X509Certificate brokenCertificate = mock(X509Certificate.class);
        CertificateEncodingException certificateFailure = new CertificateEncodingException("Broken certificate");
        when(brokenCertificate.getEncoded()).thenThrow(certificateFailure);
        when(keystoreHelper.getX509Certificate()).thenReturn(brokenCertificate);

        PromiseRuntimeException thrown = catchThrowableOfType(PromiseRuntimeException.class, () ->
            persister(new Plumber(new TaskExecutorAdapter(persisterExecutor)))
                .write(MESSAGE_ID, ASIC_FILE, streamedAsic(randomBytes(MORE_THAN_A_PIPE_HOLDS), null)));

        assertThat(Throwables.getCausalChain(thrown)).contains(certificateFailure);
        assertThreadsHaveFinished();
        // Read to the end, not closed: closing would make it reject "Pipe closed" to the caller's promise, which could
        // then report that and not the broken certificate
        assertThat(rejectedByAsicWriter).isEmpty();
        assertThat(delegate.stored.get()).isNull();
    }

    @Test
    void theThreadWritingTheAsicIsNotLeftWaitingWhenEncryptingCannotBeStarted() throws Exception {
        when(keystoreHelper.getX509Certificate()).thenReturn(certificate);
        TaskRejectedException noThreadsLeft = new TaskRejectedException("No threads left");
        TaskExecutor rejecting = task -> {
            throw noThreadsLeft;
        };

        PromiseRuntimeException thrown = catchThrowableOfType(PromiseRuntimeException.class, () ->
            persister(new Plumber(rejecting))
                .write(MESSAGE_ID, ASIC_FILE, streamedAsic(randomBytes(MORE_THAN_A_PIPE_HOLDS), null)));

        assertThat(thrown).hasCause(noThreadsLeft);
        assertThreadsHaveFinished();
        assertThat(rejectedByAsicWriter).isEmpty();
        assertThat(delegate.stored.get()).isNull();
    }

    /**
     * The promise and the thread encrypting share the executor, so one that rejects, rejects the promise first
     */
    @Test
    void theThreadWritingTheAsicIsNotLeftWaitingWhenThePromiseCannotBeStarted() throws Exception {
        when(keystoreHelper.getX509Certificate()).thenReturn(certificate);
        TaskRejectedException noThreadsLeft = new TaskRejectedException("No threads left");
        TaskExecutor rejecting = task -> {
            throw noThreadsLeft;
        };

        Throwable thrown = catchThrowable(() -> persister(new Plumber(rejecting), rejecting)
            .write(MESSAGE_ID, ASIC_FILE, streamedAsic(randomBytes(MORE_THAN_A_PIPE_HOLDS), null)));

        assertThat(Throwables.getCausalChain(thrown)).contains(noThreadsLeft);
        assertThreadsHaveFinished();
        assertThat(rejectedByAsicWriter).isEmpty();
        assertThat(delegate.stored.get()).isNull();
    }

    @Test
    void theThreadsAreNotLeftWaitingWhenStoringTheEncryptedAsicFails() throws Exception {
        when(keystoreHelper.getX509Certificate()).thenReturn(certificate);
        IOException diskFull = new IOException("Disk full");
        delegate.failAfterReading(1024, diskFull);

        PromiseRuntimeException thrown = catchThrowableOfType(PromiseRuntimeException.class, () ->
            persister(new Plumber(new TaskExecutorAdapter(persisterExecutor)))
                .write(MESSAGE_ID, ASIC_FILE, streamedAsic(randomBytes(MORE_THAN_A_PIPE_HOLDS), null)));

        // The failure to store it is the first one rejected, and not "Pipe closed" from the thread encrypting
        assertThat(Throwables.getCausalChain(thrown)).contains(diskFull);
        assertThreadsHaveFinished();
        assertThat(rejectedByAsicWriter).isEmpty();
    }

    @Test
    void aFailureWritingTheAsicReachesTheReaderAsAnIOExceptionAndIsRejectedFirst() throws Exception {
        when(keystoreHelper.getX509Certificate()).thenReturn(certificate);
        IOException brokenDownload = new IOException("Download broken");

        PromiseRuntimeException thrown = catchThrowableOfType(PromiseRuntimeException.class, () ->
            persister(new Plumber(new TaskExecutorAdapter(persisterExecutor)))
                .write(MESSAGE_ID, ASIC_FILE, streamedAsic(randomBytes(MORE_THAN_A_PIPE_HOLDS), brokenDownload)));

        assertThat(Throwables.getRootCause(thrown)).isSameAs(brokenDownload);
        assertThat(delegate.readFailure.get()).isNotNull();
        assertThat(Throwables.getRootCause(delegate.readFailure.get())).isSameAs(brokenDownload);
        assertThreadsHaveFinished();
        assertThat(rejectedByAsicWriter).hasSize(1);
        assertThat(Throwables.getRootCause(rejectedByAsicWriter.getFirst())).isSameAs(brokenDownload);
        assertThat(delegate.stored.get()).isNull();
    }

    /**
     * The promise's thread starts, but fails before it opens the input, so this thread must read it to the end
     */
    @Test
    @SuppressWarnings("unchecked")
    void theThreadWritingTheAsicIsNotLeftWaitingWhenTheTransactionCannotBeStarted() throws Exception {
        when(keystoreHelper.getX509Certificate()).thenReturn(certificate);
        CannotCreateTransactionException databaseDown = new CannotCreateTransactionException("Database down");
        TransactionTemplate failingTransactions = mock(TransactionTemplate.class);
        when(failingTransactions.execute(any())).thenThrow(databaseDown);
        ObjectProvider<TransactionTemplate> transactions = mock(ObjectProvider.class);
        when(transactions.getIfAvailable()).thenReturn(failingTransactions);
        Plumber plumber = new Plumber(new TaskExecutorAdapter(persisterExecutor));

        PromiseRuntimeException thrown = catchThrowableOfType(PromiseRuntimeException.class, () ->
            persister(plumber, new PromiseMaker(new TaskExecutorAdapter(persisterExecutor), transactions))
                .write(MESSAGE_ID, ASIC_FILE, streamedAsic(randomBytes(MORE_THAN_A_PIPE_HOLDS), null)));

        assertThat(thrown).hasCause(databaseDown);
        assertThreadsHaveFinished();
        assertThat(rejectedByAsicWriter).isEmpty();
        assertThat(delegate.stored.get()).isNull();
    }

    /**
     * As NextMoveMessageService does with an uploaded file: the caller closes the input as soon as write returns or
     * throws. The thread encrypting reads it to the end when storing fails, and must be done before write throws.
     */
    @Test
    void theInputIsReadToTheEndBeforeWriteThrowsWhenStoringFails() throws Exception {
        when(keystoreHelper.getX509Certificate()).thenReturn(certificate);
        IOException diskFull = new IOException("Disk full");
        delegate.failAfterReading(1024, diskFull);
        SlowInput upload = new SlowInput(randomBytes(MORE_THAN_A_PIPE_HOLDS));

        PromiseRuntimeException thrown;
        try (upload) {
            thrown = catchThrowableOfType(PromiseRuntimeException.class, () ->
                persister(new Plumber(new TaskExecutorAdapter(persisterExecutor)))
                    .write(MESSAGE_ID, "upload.pdf", new InputStreamResource(upload, "upload.pdf")));
            assertThat(upload.read).as("Bytes read when write threw").isEqualTo(MORE_THAN_A_PIPE_HOLDS);
        }

        assertThat(Throwables.getCausalChain(thrown)).contains(diskFull);
        assertThreadsHaveFinished();
    }

    private CryptoMessagePersisterImpl persister(Plumber plumber) {
        return persister(plumber, new TaskExecutorAdapter(persisterExecutor));
    }

    @SuppressWarnings("unchecked")
    private CryptoMessagePersisterImpl persister(Plumber plumber, TaskExecutor promiseExecutor) {
        ObjectProvider<TransactionTemplate> noTransactions = mock(ObjectProvider.class);
        return persister(plumber, new PromiseMaker(promiseExecutor, noTransactions));
    }

    private CryptoMessagePersisterImpl persister(Plumber plumber, PromiseMaker promiseMaker) {
        return new CryptoMessagePersisterImpl(delegate, keystoreHelper, props, new CreateCMSDocument(plumber),
            mock(DecryptCMSDocument.class), promiseMaker, () -> null, plumber);
    }

    /**
     * Gives at most 1 KiB a read and waits a millisecond before each, so reading it to the end takes a while
     */
    private static class SlowInput extends InputStream {

        private final byte[] bytes;
        private volatile int read;

        SlowInput(byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (read >= bytes.length) {
                return -1;
            }
            try {
                Thread.sleep(1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
            int n = Math.min(Math.min(len, 1024), bytes.length - read);
            System.arraycopy(bytes, read, b, off, n);
            read += n;
            return n;
        }
    }

    /**
     * Written in another thread while it is read, as by a PipeResource
     */
    private Resource streamedAsic(byte[] asic, IOException failureAtTheEnd) {
        Plumber asicPlumber = new Plumber(new TaskExecutorAdapter(asicExecutor));
        return new PipeResource(asicPlumber.pipe("Creating ASiC", inlet -> {
            try {
                inlet.write(asic);
                if (failureAtTheEnd != null) {
                    throw failureAtTheEnd;
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, rejectedByAsicWriter::add), "ASiC");
    }

    private void assertThreadsHaveFinished() throws InterruptedException {
        asicExecutor.shutdown();
        persisterExecutor.shutdown();
        assertThat(asicExecutor.awaitTermination(10, TimeUnit.SECONDS))
            .as("The thread writing the ASiC has finished")
            .isTrue();
        assertThat(persisterExecutor.awaitTermination(10, TimeUnit.SECONDS))
            .as("The persister's threads have finished")
            .isTrue();
    }

    private static byte[] decrypt(byte[] encrypted) throws Exception {
        CMSEnvelopedDataParser parser = new CMSEnvelopedDataParser(encrypted);
        RecipientInformation recipient = parser.getRecipientInfos().getRecipients().iterator().next();
        try (InputStream content = recipient.getContentStream(
            new JceKeyTransEnvelopedRecipient(keyPair.getPrivate()).setProvider(BouncyCastleProvider.PROVIDER_NAME))
            .getContentStream()) {
            return content.readAllBytes();
        }
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        new Random(42).nextBytes(bytes);
        return bytes;
    }

    /**
     * Reads what it is given to the end, as DBMessagePersister and FileMessagePersister do, or fails after reading part
     * of it
     */
    private static class StoringMessagePersister implements MessagePersister {

        private final AtomicReference<byte[]> stored = new AtomicReference<>();
        private final AtomicReference<IOException> readFailure = new AtomicReference<>();
        private int failAfter = -1;
        private IOException failure;

        void failAfterReading(int bytes, IOException failure) {
            this.failAfter = bytes;
            this.failure = failure;
        }

        @Override
        public void write(String messageId, String filename, Resource resource) throws IOException {
            try (InputStream inputStream = resource.getInputStream()) {
                if (failure != null) {
                    inputStream.readNBytes(failAfter);
                    throw failure;
                }
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try {
                    inputStream.transferTo(bytes);
                } catch (IOException e) {
                    readFailure.set(e);
                    throw e;
                }
                stored.set(bytes.toByteArray());
            }
        }

        @Override
        public Resource read(String messageId, String filename) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void delete(String messageId) {
            throw new UnsupportedOperationException();
        }
    }
}
