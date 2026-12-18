package no.difi.meldingsutveksling.ks.svarinn;

import com.google.common.collect.Lists;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import no.difi.meldingsutveksling.config.IntegrasjonspunktProperties;
import no.difi.move.common.dokumentpakking.domain.Document;
import no.difi.meldingsutveksling.logging.Audit;
import no.difi.move.common.io.pipe.Reject;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.io.InputStream;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static com.google.common.base.Strings.isNullOrEmpty;

@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(name = "difi.move.fiks.inn.enable", havingValue = "true")
@Component
public class SvarInnService {

    // Generous: the end markers are a few bytes
    static final int MAX_BYTES_AFTER_ENCRYPTED_CONTENT = 64 * 1024;
    // Generous: after the last file, a zip file has a record per file with its name, and an end record with a comment of
    // at most 64 KiB. This allows on the order of 100 000 files.
    static final int MAX_BYTES_AFTER_LAST_FILE = 16 * 1024 * 1024;

    private final SvarInnClient svarInnClient;
    private final SvarInnFileDecryptor decryptor;
    private final IntegrasjonspunktProperties properties;

    /**
     * Starts the download. The caller must close the returned stream when it is done with the attachments, also when it
     * fails: until then the download holds a connection to SvarInn, see {@link SvarInnClient#downloadZipFile}.
     */
    public Stream<Document> getAttachments(Forsendelse forsendelse, Reject reject) {
        InputStream encrypted = svarInnClient.downloadZipFile(forsendelse, reject);
        try {
            Resource decrypted = decryptor.decrypt(new InputStreamResource(encrypted));
            return unzip(forsendelse, decrypted, encrypted).onClose(() -> closeDownload(forsendelse, encrypted));
        } catch (Throwable t) {
            closeDownload(forsendelse, encrypted);
            throw t;
        }
    }

    private static void closeDownload(Forsendelse forsendelse, InputStream encrypted) {
        try {
            encrypted.close();
        } catch (IOException e) {
            log.warn("Could not close the download of forsendelse with id={}", forsendelse.getId(), e);
        }
    }

    /**
     * After the encrypted content, a CMS file only has the end markers of its structures, a few bytes. More than
     * {@link #MAX_BYTES_AFTER_ENCRYPTED_CONTENT} fails, so the receive does not read on after the attachments for long.
     * <p>
     * This finds a download that fails after the encrypted content, but not one that just ends early there, as a
     * response without a length (neither Content-Length nor chunked) does when the connection is closed: the end markers
     * are not checked. The attachments are whole then, since the decryption fails when the encrypted content is cut
     * off, and the rest is not used.
     */
    private static void readRestOfDownload(Forsendelse forsendelse, InputStream download) throws IOException {
        if (download.readNBytes(MAX_BYTES_AFTER_ENCRYPTED_CONTENT + 1).length > MAX_BYTES_AFTER_ENCRYPTED_CONTENT) {
            throw new IOException("More than %d bytes after the encrypted content of forsendelse with id=%s"
                    .formatted(MAX_BYTES_AFTER_ENCRYPTED_CONTENT, forsendelse.getId()));
        }
    }

    /**
     * Reads the rest of the decrypted file after the last file in the zip, from where the ZipInputStream stopped: it has
     * read up to some 540 bytes further, which are not counted. More than {@link #MAX_BYTES_AFTER_LAST_FILE} fails, so
     * the receive does not read on after the attachments for long.
     */
    private static void readRestOfDecryptedFile(Forsendelse forsendelse, InputStream decrypted) throws IOException {
        byte[] buffer = new byte[8192];
        long read = 0;
        int n;
        // No more than one byte past the limit, which is enough to know it is passed
        while (read <= MAX_BYTES_AFTER_LAST_FILE
                && (n = decrypted.read(buffer, 0, (int) Math.min(buffer.length, MAX_BYTES_AFTER_LAST_FILE + 1L - read))) >= 0) {
            read += n;
        }
        if (read > MAX_BYTES_AFTER_LAST_FILE) {
            throw new IOException("More than %d bytes after the last file in the zip file of forsendelse with id=%s"
                    .formatted(MAX_BYTES_AFTER_LAST_FILE, forsendelse.getId()));
        }
    }

    private Stream<Document> unzip(Forsendelse forsendelse, Resource decrypted, InputStream download) {
        try {
            Iterator<Document> sourceIterator = getDocumentIterator(forsendelse, decrypted.getInputStream(), download);
            Iterable<Document> iterable = () -> sourceIterator;
            return StreamSupport.stream(iterable.spliterator(), false);
        } catch (IOException e) {
            throw new IllegalStateException("Could not unzip file!", e);
        }
    }

    @NonNull
    private Iterator<Document> getDocumentIterator(Forsendelse forsendelse, InputStream inputStream, InputStream download) {
        Map<String, String> mimeTypeMap = forsendelse.getFilmetadata()
                .stream()
                .collect(Collectors.toMap(Forsendelse.Filmetadata::getFilnavn, Forsendelse.Filmetadata::getMimetype));

        return new Iterator<Document>() {

            private final ZipInputStream stream = new ZipInputStream(inputStream);
            private ZipEntry entry;
            private boolean drained;
            // Thrown again if asked again, so a failure there is never followed by a clean end
            private IOException drainFailure;

            @Override
            @SneakyThrows
            public boolean hasNext() {
                if (drainFailure != null) {
                    throw drainFailure;
                }
                if (entry == null) {
                    entry = stream.getNextEntry();
                }
                if (entry == null && !drained) {
                    try {
                        // getNextEntry also returns null when the file ends where an entry should start, as when it is
                        // cut off between entries, and the decryption then ends with an EOFException that getNextEntry
                        // swallows. Reading the rest of the decrypted file makes that fail.
                        readRestOfDecryptedFile(forsendelse, inputStream);
                        // The decryption can end before the download does, and the download is closed when the
                        // attachments are, which hides a failure after that. Reading the download to its end makes such
                        // a failure fail this, also when only bytes after the encrypted content are lost: the file is
                        // then retried, though it may be whole. Nothing else reads the download any more.
                        readRestOfDownload(forsendelse, download);
                    } catch (IOException e) {
                        drainFailure = e;
                        throw e;
                    }
                    drained = true;
                }

                return entry != null;
            }

            @Override
            public Document next() {
                if (hasNext()) {
                    Document file = Document.builder()
                            .filename(entry.getName())
                            .mimeType(mimeTypeMap.get(entry.getName()))
                            .resource(getResource(stream))
                            .build();
                    entry = null;
                    return file;
                }

                throw new NoSuchElementException();
            }

            private Resource getResource(ZipInputStream inputStream) {
                return new InputStreamResource(StreamUtils.nonClosing(inputStream));
            }
        };
    }

    public List<Forsendelse> getForsendelser() {
        final List<Forsendelse> forsendelser = Lists.newArrayList();
        if (!isNullOrEmpty(properties.getFiks().getInn().getUsername())) {
            forsendelser.addAll(svarInnClient.checkForNewMessages(properties.getFiks().getInn().getOrgnr()));
        }
        properties.getFiks().getInn().getPaaVegneAv().keySet().forEach(orgnr -> {
            forsendelser.addAll(svarInnClient.checkForNewMessages(orgnr));
        });

        if (!forsendelser.isEmpty()) {
            Audit.info("%d new messages in FIKS".formatted(forsendelser.size()));
        }
        return forsendelser;
    }

    public void confirmMessage(Forsendelse forsendelse) {
        svarInnClient.confirmMessage(forsendelse);
    }

    /**
     * Tells Fiks that receiving the forsendelse failed permanently, so it is not delivered again. Cannot be undone.
     */
    public void setPermanentErrorStateForMessage(Forsendelse forsendelse, String feilmelding) {
        svarInnClient.setErrorStateForMessage(forsendelse, feilmelding);
    }
}
