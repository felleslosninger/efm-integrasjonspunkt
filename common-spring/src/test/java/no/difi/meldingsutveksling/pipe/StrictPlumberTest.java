package no.difi.meldingsutveksling.pipe;

import lombok.Lombok;
import no.difi.move.common.io.pipe.Reject;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StrictPlumberTest {

    private final StrictPlumber plumber = new StrictPlumber(new SimpleAsyncTaskExecutor());
    private final List<Throwable> rejected = new CopyOnWriteArrayList<>();
    private final Reject reject = rejected::add;

    @Test
    void returnsWhatTheWriterWrote() throws IOException {
        try (InputStream pipe = plumber.pipe("test", output -> write(output, "the whole file"), reject)) {
            assertThat(new String(pipe.readAllBytes(), UTF_8)).isEqualTo("the whole file");
        }
        assertThat(rejected).isEmpty();
    }

    @Test
    void readingFailsWhereTheWriterFailed() throws IOException {
        IllegalStateException failure = new IllegalStateException("broken off");
        try (InputStream pipe = plumber.pipe("test", output -> {
            write(output, "half the ");
            throw failure;
        }, reject)) {
            assertThat(new String(pipe.readNBytes(9), UTF_8)).isEqualTo("half the ");
            assertThatThrownBy(pipe::read).isInstanceOf(IOException.class).hasCause(failure);
            // Also when reading again, and when reading into an array
            assertThatThrownBy(() -> pipe.read(new byte[10])).isInstanceOf(IOException.class).hasCause(failure);
        }
        // Rejected before the reader could see the failure
        assertThat(rejected).containsExactly(failure);
    }

    @Test
    void readingFailsWithoutAnEndOfFileException() throws IOException {
        // Readers like ZipInputStream.getNextEntry take an EOFException for the end, so the writer's must not reach the reader as one
        EOFException failure = new EOFException("unexpected end of the response");
        try (InputStream pipe = plumber.pipe("test", output -> {
            throw Lombok.sneakyThrow(failure);
        }, reject)) {
            assertThatThrownBy(pipe::read)
                .isInstanceOf(IOException.class)
                .isNotInstanceOf(EOFException.class)
                .hasCause(failure);
        }
    }

    @Test
    void readingFailsAlsoWhenTheWriterClosedTheOutputBeforeItFailed() throws IOException {
        IllegalStateException failure = new IllegalStateException("broken off");
        try (InputStream pipe = plumber.pipe("test", output -> {
            write(output, "half the ");
            close(output);
            throw failure;
        }, reject)) {
            assertThatThrownBy(pipe::readAllBytes).isInstanceOf(IOException.class).hasCause(failure);
        }
    }

    @Test
    void readingFailsAlsoWhenTheWriterThrowsACheckedException() throws IOException {
        IOException failure = new IOException("connection reset");
        try (InputStream pipe = plumber.pipe("test", output -> {
            throw Lombok.sneakyThrow(failure);
        }, reject)) {
            assertThatThrownBy(pipe::readAllBytes).isInstanceOf(IOException.class).hasCause(failure);
        }
        assertThat(rejected).containsExactly(failure);
    }

    @Test
    void readingFailsWhenTheInputFails() throws IOException {
        IllegalStateException failure = new IllegalStateException("broken off");
        InputStream first = plumber.pipe("first", output -> {
            write(output, "half the ");
            throw failure;
        }, reject);
        try (InputStream second = plumber.pipe("second", first, (input, output) -> {
            try {
                input.transferTo(output);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, reject)) {
            assertThatThrownBy(second::readAllBytes).isInstanceOf(IOException.class).hasRootCause(failure);
        }
        // The first failure is the one that went to reject first
        assertThat(rejected.getFirst()).isSameAs(failure);
    }

    @Test
    void closesTheInputAfterTheFailureIsRejected() throws IOException {
        IllegalStateException failure = new IllegalStateException("broken off");
        AtomicReference<List<Throwable>> rejectedWhenClosed = new AtomicReference<>();
        InputStream input = new ByteArrayInputStream(new byte[0]) {
            @Override
            public void close() {
                rejectedWhenClosed.set(List.copyOf(rejected));
            }
        };
        try (InputStream pipe = plumber.pipe("test", input, (in, output) -> {
            throw failure;
        }, reject)) {
            assertThatThrownBy(pipe::readAllBytes).isInstanceOf(IOException.class).hasCause(failure);
        }
        // Closed before the reader sees the end
        assertThat(rejectedWhenClosed.get()).containsExactly(failure);
    }

    @Test
    void closesTheInputWhenTheWriterIsDone() throws IOException {
        AtomicBoolean closed = new AtomicBoolean();
        InputStream input = closeRecording(closed);
        try (InputStream pipe = plumber.pipe("test", input, (in, output) -> write(output, "done"), reject)) {
            assertThat(new String(pipe.readAllBytes(), UTF_8)).isEqualTo("done");
        }
        assertThat(closed).isTrue();
    }

    @Test
    void closesTheInputWhenTheWriterCannotBeStarted() {
        TaskRejectedException full = new TaskRejectedException("No thread available");
        StrictPlumber noThreads = new StrictPlumber(task -> {
            throw full;
        });
        AtomicBoolean closed = new AtomicBoolean();
        InputStream input = closeRecording(closed);

        assertThatThrownBy(() -> noThreads.pipe("test", input, (in, output) -> write(output, "never"), reject))
            .isSameAs(full);
        assertThat(closed).isTrue();
    }

    @Test
    void writerFailsWhenTheReaderClosesBeforeTheEnd() throws Exception {
        CountDownLatch failed = new CountDownLatch(1);
        InputStream pipe = plumber.pipe("test", output -> {
            while (true) {
                write(output, "more than the reader wants ");
            }
        }, t -> {
            rejected.add(t);
            failed.countDown();
        });
        pipe.read();
        pipe.close();

        assertThat(failed.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(rejected.getFirst()).isInstanceOf(UncheckedIOException.class);
    }

    private static InputStream closeRecording(AtomicBoolean closed) {
        return new ByteArrayInputStream(new byte[0]) {
            @Override
            public void close() {
                closed.set(true);
            }
        };
    }

    private static void write(OutputStream output, String text) {
        try {
            output.write(text.getBytes(UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void close(OutputStream output) {
        try {
            output.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
