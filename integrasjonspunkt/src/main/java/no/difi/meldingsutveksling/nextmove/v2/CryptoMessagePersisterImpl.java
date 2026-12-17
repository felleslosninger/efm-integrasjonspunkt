package no.difi.meldingsutveksling.nextmove.v2;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.api.CryptoMessagePersister;
import no.difi.meldingsutveksling.api.MessagePersister;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.meldingsutveksling.nextmove.NextMoveRuntimeException;
import no.difi.meldingsutveksling.nextmove.message.BugFix610;
import no.difi.move.common.cert.KeystoreHelper;
import no.difi.move.common.dokumentpakking.CreateCMSDocument;
import no.difi.move.common.dokumentpakking.DecryptCMSDocument;
import no.difi.move.common.io.OutputStreamResource;
import no.difi.move.common.io.pipe.Pipe;
import no.difi.move.common.io.pipe.Plumber;
import no.difi.move.common.io.pipe.Promise;
import no.difi.move.common.io.pipe.PromiseMaker;
import no.difi.move.common.io.pipe.Reject;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.util.function.Supplier;

import static no.difi.meldingsutveksling.NextMoveConsts.ASIC_FILE;

@Slf4j
@Component
@RequiredArgsConstructor
public class CryptoMessagePersisterImpl implements CryptoMessagePersister {

    private final MessagePersister delegate;
    private final KeystoreHelper keystoreHelper;
    private final IntegrasjonspunktProperties props;
    private final CreateCMSDocument createCMSDocument;
    private final DecryptCMSDocument decryptCMSDocument;
    private final PromiseMaker promiseMaker;
    private final Supplier<AlgorithmIdentifier> algorithmIdentifierSupplier;
    private final Plumber plumber;

    /**
     * Encrypts the input in another thread while the delegate stores it.
     * <p>
     * The input may be written by another thread while it is read, as a {@link no.difi.move.common.io.pipe.PipeResource}
     * is. No caller gives one today (uploaded files are read from the request), but nothing stops one. That thread waits for a reader when it has written more than the pipe holds, so the input is read to the end also when
     * encrypting fails, cannot be started, or stops since storing failed. It is read to the end and not just closed,
     * since that thread would then fail with "Pipe closed" and give it to the reject of its own promise, which may be
     * the caller's, before the failure here has reached it. A failure in that thread still makes reading the input
     * fail, so it is what fails encrypting and storing. Should that thread fail while the input is read to the end
     * after encrypting failed, its own failure may reach its promise first.
     */
    public void write(String messageId, String filename, Resource input) throws IOException {
        Promise<Void> promise;
        try {
            promise = promiseMaker.promise(reject -> {
                encryptAndStore(messageId, filename, input, reject);
                return null;
            });
        } catch (RuntimeException | Error e) {
            // The promise's thread could not be started, so the input was never opened
            readToTheEndAndClose(input, messageId, filename, e);
            throw e;
        }
        promise.await();
    }

    private void encryptAndStore(String messageId, String filename, Resource input, Reject reject) {
        // Closed only by the thread encrypting, or here if that thread was never started
        InputStream plain = new ReadToTheEndOnClose(openInput(messageId, filename, input));
        Pipe encrypted;
        try {
            CreateCMSDocument.Input encryptInput = CreateCMSDocument.Input.builder()
                .resource(new InputStreamResource(plain, input.getDescription()))
                .certificate(keystoreHelper.getX509Certificate())
                .keyEncryptionScheme(algorithmIdentifierSupplier.get())
                .build();
            encrypted = plumber.pipe("Encrypting %s for messageId: %s".formatted(filename, messageId),
                inlet -> encrypt(encryptInput, plain, inlet), reject);
        } catch (RuntimeException | Error e) {
            // Encrypting was not started, so nothing else reads the input
            closeQuietly(plain, messageId, filename, e);
            throw e;
        }
        // Read as a step: the failure that closing the encrypted stream causes in the thread encrypting, also when the
        // delegate closes it before the end, is not rejected, and a failure of storing is rejected
        encrypted.andFinally(encryptedStream -> store(messageId, filename, encryptedStream, input));
    }

    private InputStream openInput(String messageId, String filename, Resource input) {
        InputStream inputStream;
        try {
            inputStream = input.getInputStream();
        } catch (IOException e) {
            throw writingFailed(messageId, filename, e);
        }
        if (!shouldApplyZipHeaderPatch(filename)) {
            return inputStream;
        }
        try {
            return BugFix610.applyPatch(inputStream, messageId);
        } catch (IOException e) {
            NextMoveRuntimeException failure = writingFailed(messageId, filename, e);
            closeQuietly(new ReadToTheEndOnClose(inputStream), messageId, filename, failure);
            throw failure;
        } catch (RuntimeException e) {
            closeQuietly(new ReadToTheEndOnClose(inputStream), messageId, filename, e);
            throw e;
        }
    }

    private static void readToTheEndAndClose(Resource input, String messageId, String filename, Throwable failure) {
        try {
            closeQuietly(new ReadToTheEndOnClose(input.getInputStream()), messageId, filename, failure);
        } catch (IOException | RuntimeException e) {
            failure.addSuppressed(e);
        }
    }

    private static NextMoveRuntimeException writingFailed(String messageId, String filename, IOException e) {
        return new NextMoveRuntimeException("Writing of file %s failed for messageId: %s".formatted(filename, messageId), e);
    }

    /**
     * Closes the input when encrypting is done or fails, also before encrypting has read it
     */
    private void encrypt(CreateCMSDocument.Input input, InputStream plain, PipedOutputStream inlet) {
        try (plain) {
            createCMSDocument.encrypt(input, new OutputStreamResource(inlet));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void store(String messageId, String filename, InputStream encrypted, Resource input) {
        try {
            delegate.write(messageId, filename, new InputStreamResource(encrypted, "Encrypted " + input.getDescription()));
        } catch (IOException e) {
            throw writingFailed(messageId, filename, e);
        }
    }

    /**
     * Keeps the failure that made it close the input as the one that is thrown
     */
    private static void closeQuietly(InputStream inputStream, String messageId, String filename, Throwable failure) {
        try {
            inputStream.close();
        } catch (IOException | RuntimeException e) {
            log.debug("Could not close file {} for messageId: {}", filename, messageId, e);
            failure.addSuppressed(e);
        }
    }

    private boolean shouldApplyZipHeaderPatch(String filename) {
        return Boolean.TRUE.equals(props.getNextmove().getApplyZipHeaderPatch()) && ASIC_FILE.equals(filename);
    }

    @Override
    public Resource read(String messageId, String filename) throws IOException {
        Resource encrypted = delegate.read(messageId, filename);
        return decryptCMSDocument.decrypt(getDecryptInput(encrypted));
    }

    private DecryptCMSDocument.Input getDecryptInput(Resource encrypted) {
        return DecryptCMSDocument.Input.builder()
            .keystoreHelper(keystoreHelper)
            .resource(encrypted)
            .build();
    }

    public void delete(String messageId) throws IOException {
        delegate.delete(messageId);
    }

    /**
     * Reads what is left to the end before it is closed, so a thread writing it is neither left waiting for a reader
     * nor fails since the reader is gone. Closing it more than once does nothing.
     */
    private static final class ReadToTheEndOnClose extends FilterInputStream {

        private boolean closed;

        private ReadToTheEndOnClose(InputStream in) {
            super(in);
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            try {
                in.transferTo(OutputStream.nullOutputStream());
            } catch (IOException | RuntimeException e) {
                // A thread writing it gives its own failure to its reject, and the reader has seen it if it read on
                log.debug("Could not read the input to the end before closing it", e);
            } finally {
                in.close();
            }
        }
    }
}
