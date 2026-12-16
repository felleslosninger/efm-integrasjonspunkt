package no.difi.meldingsutveksling.pipe;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import no.difi.move.common.io.pipe.Plumber;
import no.difi.move.common.io.pipe.Reject;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Like {@link Plumber} from move-common, but the reader cannot take what was written before the writer failed for all
 * of it. With {@link Plumber}, a writer that fails closes the pipe as if it had finished, so the reader gets the end of
 * the stream, and the failure only goes to reject. The reader may then have stored the cut off data, and committed it,
 * before anyone sees the rejection. Here, the reader gets an IOException where the end would have been. It is not an
 * EOFException, since some readers take that for the end too.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StrictPlumber {

    // As in Plumber
    private static final int BUFFER_SIZE = 32768;

    private final TaskExecutor taskExecutor;

    /**
     * Runs the writer in another thread, and returns what it writes. If the writer fails, the failure is given to
     * reject, and reading the returned stream to the end fails with it as the cause. The reader must close the
     * returned stream, also when it stops reading before the end: then the writer fails on its next write.
     *
     * @param writer writes to the given stream. Closing it does nothing: it is closed when the writer returns
     */
    public InputStream pipe(String description, Consumer<OutputStream> writer, Reject reject) {
        return pipe(description, InputStream.nullInputStream(), (input, output) -> writer.accept(output), reject);
    }

    /**
     * Like {@link #pipe(String, Consumer, Reject)}, but the writer reads from the given input, as when pipes are
     * chained. The input is closed when the writer is done, also when it fails or cannot be started, since the thread
     * writing the input could else wait for a reader forever. A failure is given to reject before the input is closed,
     * so the failure that closing causes in the thread writing the input is not the one that is reported.
     *
     * @param writer reads the given input and writes to the given output. Closing the output does nothing: it is
     *               closed when the writer returns
     */
    public InputStream pipe(String description, InputStream input, BiConsumer<InputStream, OutputStream> writer, Reject reject) {
        PipedInputStream outlet = new PipedInputStream(BUFFER_SIZE);
        PipedOutputStream inlet = connect(outlet);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            taskExecutor.execute(() -> {
                try {
                    // Closed below, after a failure is set: if the writer could close it, the reader could see the end
                    // before the failure
                    writer.accept(input, StreamUtils.nonClosing(inlet));
                } catch (Throwable t) {
                    // Both before the inlet is closed: then the reader cannot reach the end without seeing the failure,
                    // and this failure is rejected before any failure it causes in the reader
                    failure.set(t);
                    reject.reject(t);
                } finally {
                    closeQuietly(description, input);
                    closeQuietly(description, inlet);
                }
            });
        } catch (Throwable t) {
            // Also an Error, like OutOfMemoryError when no thread can be created
            closeQuietly(description, input);
            throw t;
        }
        return new FilterInputStream(outlet) {

            @Override
            public int read() throws IOException {
                return failIfEnd(super.read());
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return failIfEnd(super.read(b, off, len));
            }

            private int failIfEnd(int result) throws IOException {
                Throwable t = failure.get();
                if (result < 0 && t != null) {
                    // Never an EOFException: readers like ZipInputStream.getNextEntry take that for the end
                    throw new IOException(description + " failed", t);
                }
                return result;
            }
        };
    }

    private static PipedOutputStream connect(PipedInputStream outlet) {
        try {
            return new PipedOutputStream(outlet);
        } catch (IOException e) {
            // Only thrown if the outlet is connected already, and it is new
            throw new UncheckedIOException(e);
        }
    }

    private static void closeQuietly(String description, AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception e) {
            log.debug("Could not close a stream of: {}", description, e);
        }
    }
}
