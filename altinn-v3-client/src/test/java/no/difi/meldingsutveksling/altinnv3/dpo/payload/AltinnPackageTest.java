package no.difi.meldingsutveksling.altinnv3.dpo.payload;

import jakarta.xml.bind.JAXBException;
import no.difi.meldingsutveksling.altinnv3.dpo.InvalidAltinnPackageException;
import org.apache.commons.io.FileUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationContext;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static no.difi.meldingsutveksling.NextMoveConsts.ASIC_FILE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class AltinnPackageTest {

    private static final File TMP_FILES = new File(FileUtils.getTempDirectory(), "integrasjonspunkt");

    @TempDir
    private File dir;

    /**
     * Unique to each test, so its temporary file is told apart from those of other processes using the folder
     */
    private final byte[] asic = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);

    @Test
    void from_ContentAfterTheAsicCannotBeRead_TheTemporaryAsicFileIsDeleted() throws IOException {
        File altinnZip = altinnZip(ASIC_FILE, "content.xml");
        Set<String> tmpFilesBefore = tmpFiles();

        assertThatThrownBy(() -> AltinnPackage.from(altinnZip, mock(ApplicationContext.class)))
            .isInstanceOf(JAXBException.class);

        assertThat(temporaryAsicFilesCreatedSince(tmpFilesBefore)).isEmpty();
    }

    @Test
    void from_MoreThanOneAsic_IsInvalidAndNoTemporaryAsicFileIsLeft() throws IOException {
        File altinnZip = altinnZip(ASIC_FILE, ASIC_FILE);
        Set<String> tmpFilesBefore = tmpFiles();

        assertThatThrownBy(() -> AltinnPackage.from(altinnZip, mock(ApplicationContext.class)))
            .isInstanceOf(InvalidAltinnPackageException.class);

        assertThat(temporaryAsicFilesCreatedSince(tmpFilesBefore)).isEmpty();
    }

    /**
     * The asic entries hold [asic]. A content.xml entry is not XML, so it cannot be read.
     */
    private File altinnZip(String... entries) throws IOException {
        File altinnZip = new File(dir, "altinn.zip");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(altinnZip))) {
            // ZipOutputStream refuses two entries with the same name, so the second is renamed afterwards
            for (int i = 0; i < entries.length; i++) {
                zip.putNextEntry(new ZipEntry(i > 0 && entries[i].equals(entries[0]) ? "asic.zap" : entries[i]));
                zip.write(entries[i].equals(ASIC_FILE) ? asic : "not xml".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        if (entries.length > 1 && entries[1].equals(entries[0])) {
            renameInCentralDirectory(altinnZip, "asic.zap", entries[0]);
        }
        return altinnZip;
    }

    private static void renameInCentralDirectory(File zip, String from, String to) throws IOException {
        byte[] bytes = Files.readAllBytes(zip.toPath());
        byte[] fromBytes = from.getBytes(StandardCharsets.UTF_8);
        byte[] toBytes = to.getBytes(StandardCharsets.UTF_8);
        assertThat(toBytes).hasSameSizeAs(fromBytes);
        for (int i = 0; i + fromBytes.length <= bytes.length; i++) {
            if (Arrays.equals(bytes, i, i + fromBytes.length, fromBytes, 0, fromBytes.length)) {
                System.arraycopy(toBytes, 0, bytes, i, toBytes.length);
            }
        }
        Files.write(zip.toPath(), bytes);
    }

    private static Set<String> tmpFiles() {
        String[] names = TMP_FILES.list();
        return names == null ? Set.of() : Set.of(names);
    }

    private List<File> temporaryAsicFilesCreatedSince(Set<String> before) {
        return tmpFiles().stream()
            .filter(name -> !before.contains(name))
            .map(name -> new File(TMP_FILES, name))
            .filter(file -> {
                try {
                    // Only a file of the same size is read, so a large file of another process is not
                    return file.length() == asic.length && Arrays.equals(Files.readAllBytes(file.toPath()), asic);
                } catch (IOException e) {
                    // Deleted or still being written by another process
                    return false;
                }
            })
            .toList();
    }
}
