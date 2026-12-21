package no.difi.meldingsutveksling.fiks.svarinn;

import no.difi.meldingsutveksling.domain.sbdh.StandardBusinessDocument;
import no.difi.move.common.io.pipe.Pipe;
import no.difi.move.common.io.pipe.PipeResource;
import no.difi.move.common.io.pipe.Plumber;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.core.task.support.TaskExecutorAdapter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class SvarInnPackageTest {

    private final List<String> events = new ArrayList<>();
    private final TrackedStream asicStream = new TrackedStream(new byte[1000]);
    private final SvarInnPackage svarInnPackage = new SvarInnPackage(mock(StandardBusinessDocument.class),
        new InputStreamResource(asicStream, "Encrypted ASiC-E"), () -> events.add("download stopped"));

    @Test
    void close_AsicNeverOpened_StopsTheDownloadAndThenReadsTheAsicToTheEndAndClosesIt() {
        svarInnPackage.close();

        assertThat(events).containsExactly("download stopped", "asic read to the end", "asic closed");
    }

    @Test
    void close_AsicClosedBeforeTheEnd_ItIsReadToTheEndAndClosedOnlyWithThePackage() throws IOException {
        Resource asic = svarInnPackage.getAsic();
        InputStream inputStream = asic.getInputStream();
        assertThat(inputStream.readNBytes(100)).hasSize(100);
        inputStream.close();

        assertThat(events).isEmpty();
        assertThatThrownBy(inputStream::read).isInstanceOf(IOException.class).hasMessage("Stream closed");
        svarInnPackage.close();

        assertThat(events).containsExactly("download stopped", "asic read to the end", "asic closed");
    }

    @Test
    void getInputStream_AsicCanOnlyBeOpenedOnce() throws IOException {
        Resource asic = svarInnPackage.getAsic();
        asic.getInputStream();

        assertThatThrownBy(asic::getInputStream).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void getInputStream_AfterThePackageIsClosed_Fails() {
        svarInnPackage.close();

        assertThatThrownBy(() -> svarInnPackage.getAsic().getInputStream()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void close_StoppingTheDownloadFails_TheAsicIsStillReadToTheEnd() {
        RuntimeException failure = new IllegalStateException("Could not stop the download");
        SvarInnPackage failing = new SvarInnPackage(mock(StandardBusinessDocument.class),
            new InputStreamResource(asicStream, "Encrypted ASiC-E"), () -> {
            throw failure;
        });

        assertThatThrownBy(failing::close).isSameAs(failure);

        assertThat(events).containsExactly("asic read to the end", "asic closed");
    }

    @Test
    void close_MoreThanOnce_DoesNothingMore() {
        svarInnPackage.close();
        svarInnPackage.close();

        assertThat(events).containsExactly("download stopped", "asic read to the end", "asic closed");
    }

    @Test
    void getAsic_ExistsAndIsOpenWithoutBeingRead() {
        Resource asic = svarInnPackage.getAsic();

        assertThat(asic.exists()).isTrue();
        assertThat(asic.isOpen()).isTrue();
        assertThat(events).isEmpty();
    }

    /**
     * Reading a pipe stops at once when the thread is interrupted and it has to wait for the writer. The asic is then
     * closed, so the writer fails instead of waiting for a reader.
     */
    @Test
    void close_Interrupted_ClosesTheAsicSoTheWriterFinishesAndKeepsTheInterrupt() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        List<Throwable> rejected = new CopyOnWriteArrayList<>();
        try {
            Pipe pipe = new Plumber(new TaskExecutorAdapter(executor)).pipe("Creating ASiC-E", inlet -> {
                try {
                    byte[] chunk = new byte[8192];
                    while (!Thread.currentThread().isInterrupted()) {
                        inlet.write(chunk);
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }, rejected::add);
            SvarInnPackage interrupted = new SvarInnPackage(mock(StandardBusinessDocument.class),
                new PipeResource(pipe, "Encrypted ASiC-E"), () -> events.add("download stopped"));

            Thread.currentThread().interrupt();
            interrupted.close();

            assertThat(Thread.interrupted()).as("The interrupt is kept").isTrue();
            executor.shutdown();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).as("The writer has finished").isTrue();
            assertThat(rejected).singleElement().satisfies(t -> assertThat(t).hasRootCauseMessage("Pipe closed"));
        } finally {
            Thread.interrupted();
            executor.shutdownNow();
        }
    }

    @Test
    void close_WithoutAsic_StopsTheDownload() {
        SvarInnPackage withoutAsic = new SvarInnPackage(mock(StandardBusinessDocument.class), null,
            () -> events.add("download stopped"));

        withoutAsic.close();

        assertThat(withoutAsic.getAsic()).isNull();
        assertThat(events).containsExactly("download stopped");
    }

    /**
     * Not a ByteArrayInputStream itself, since its transferTo does not read through read
     */
    private final class TrackedStream extends InputStream {

        private final InputStream in;

        private TrackedStream(byte[] buf) {
            this.in = new ByteArrayInputStream(buf);
        }

        @Override
        public int read() throws IOException {
            return seeEnd(in.read());
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return seeEnd(in.read(b, off, len));
        }

        private int seeEnd(int read) {
            if (read < 0) {
                events.add("asic read to the end");
            }
            return read;
        }

        @Override
        public void close() {
            events.add("asic closed");
        }
    }
}
