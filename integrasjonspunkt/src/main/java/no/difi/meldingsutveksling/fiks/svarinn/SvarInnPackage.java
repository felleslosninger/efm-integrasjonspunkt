package no.difi.meldingsutveksling.fiks.svarinn;

import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.SocketTimeoutException;

/**
 * Must be closed when the asic has been read, or when reading it failed: the asic is created while the forsendelse is
 * downloaded, and closing stops the download, so it does not hold on to its connection to SvarInn.
 * <p>
 * The asic is written by other threads while it is read, as a {@link no.difi.move.common.io.pipe.PipeResource}, and
 * they wait for a reader when they have written more than the pipe holds. Closing the package therefore also reads
 * what is left of the asic to the end, so they are not left waiting when whoever read it stopped before the end, or
 * never opened it. The stream the asic gives does not close the asic when it is closed: the package does. Else
 * whoever reads it could close it before the end, as the message persisters do when storing fails, and the thread
 * writing it would give "Pipe closed" to the reject of its promise, the caller's, before the failure of storing had
 * reached it. A caller that fails must therefore reject its failure before it closes the package, since stopping the
 * download makes those threads fail too, and they give that to the same reject.
 */
@Slf4j
public class SvarInnPackage implements AutoCloseable {

    private final StandardBusinessDocument sbd;
    private final AsicResource asic;
    private final Runnable onClose;
    private boolean closed;

    public SvarInnPackage(StandardBusinessDocument sbd, Resource asic, Runnable onClose) {
        this.sbd = sbd;
        this.asic = asic != null ? new AsicResource(asic) : null;
        this.onClose = onClose;
    }

    public StandardBusinessDocument getSbd() {
        return sbd;
    }

    /**
     * Can be read once, and is closed with the package
     */
    public Resource getAsic() {
        return asic;
    }

    /**
     * Stops the download, and then reads what is left of the asic to the end and closes it. In that order, so the rest
     * of the forsendelse is not downloaded and encrypted only to be thrown away: the threads writing the asic fail the
     * next time they read from the download, and reading the asic to the end then reads little more than what they had
     * written before. A thread that already waits for the download when it is stopped, fails only when the download
     * writes again, fails or times out, so this may wait that long. When the asic has been read to the end, so has the
     * download, and stopping it changes nothing. Closing it more than once does nothing.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            onClose.run();
        } finally {
            if (asic != null) {
                asic.readToTheEndAndClose();
            }
        }
    }

    /**
     * Gives the stream of the asic once, as the asic does, and keeps it so the package can read it to the end. Closing
     * that stream only stops it from being read further.
     */
    private static final class AsicResource extends AbstractResource {

        private final Resource asic;
        private InputStream opened;
        private boolean closed;

        private AsicResource(Resource asic) {
            this.asic = asic;
        }

        @Override
        public synchronized InputStream getInputStream() throws IOException {
            if (closed) {
                throw new IllegalStateException("Closed with its package: " + getDescription());
            }
            if (opened != null) {
                throw new IllegalStateException("Can only be read once: " + getDescription());
            }
            opened = asic.getInputStream();
            return new ClosedByThePackage(opened);
        }

        /**
         * Can only be read once, as an InputStreamResource
         */
        @Override
        public boolean isOpen() {
            return true;
        }

        /**
         * Without opening it: the default would open and close the one stream there is
         */
        @Override
        public boolean exists() {
            return true;
        }

        @Override
        public String getDescription() {
            return asic.getDescription();
        }

        /**
         * Opens the asic if it was never opened. A failure here is only logged: a thread writing the asic gives its own
         * failure to its reject, and whoever read the asic to the end has seen it. If reading is interrupted, the asic is
         * closed without being read to the end: then a thread writing it may give "Pipe closed" to its reject.
         */
        private void readToTheEndAndClose() {
            InputStream inputStream;
            synchronized (this) {
                if (closed) {
                    return;
                }
                closed = true;
                inputStream = opened;
            }
            try {
                if (inputStream == null) {
                    inputStream = asic.getInputStream();
                }
                inputStream.transferTo(OutputStream.nullOutputStream());
            } catch (InterruptedIOException e) {
                // Reading stops without setting the interrupt again. A read timeout is no interrupt.
                if (!(e instanceof SocketTimeoutException)) {
                    Thread.currentThread().interrupt();
                }
                log.debug("Could not read {} to the end before closing it", getDescription(), e);
            } catch (IOException | RuntimeException e) {
                log.debug("Could not read {} to the end before closing it", getDescription(), e);
            } finally {
                closeQuietly(inputStream);
            }
        }

        private void closeQuietly(InputStream inputStream) {
            if (inputStream == null) {
                return;
            }
            try {
                inputStream.close();
            } catch (IOException | RuntimeException e) {
                log.debug("Could not close {}", getDescription(), e);
            }
        }
    }

    /**
     * Fails when read after it is closed, but leaves the stream it reads open
     */
    private static final class ClosedByThePackage extends FilterInputStream {

        private volatile boolean closed;

        private ClosedByThePackage(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            ensureOpen();
            return super.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            ensureOpen();
            return super.read(b, off, len);
        }

        @Override
        public long skip(long n) throws IOException {
            ensureOpen();
            return super.skip(n);
        }

        @Override
        public int available() throws IOException {
            ensureOpen();
            return super.available();
        }

        @Override
        public void close() {
            closed = true;
        }

        private void ensureOpen() throws IOException {
            if (closed) {
                throw new IOException("Stream closed");
            }
        }
    }
}
