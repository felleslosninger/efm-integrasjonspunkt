package no.difi.meldingsutveksling;

import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public class TmpFileTest {

    @Test
    public void testTmpFile() throws IOException {
        byte[] data = "foo".getBytes(StandardCharsets.UTF_8);
        TmpFile tmpFile = TmpFile.create();
        OutputStream os = tmpFile.getOutputStream();
        IOUtils.write(data, os);
        os.close();

        InputStream is = tmpFile.getInputStream();
        byte[] inBytes = IOUtils.toByteArray(is);
        is.close();
        Assertions.assertArrayEquals(inBytes, data);
        tmpFile.delete();
    }

    @Test
    public void create_CopyingFails_NoFileIsLeft() {
        File tmpFiles = new File(FileUtils.getTempDirectory(), "integrasjonspunkt");
        // Unique to this test, so the file copied to is told apart from those of other processes using the folder
        byte[] copied = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
        Set<File> copiedTo = new HashSet<>();
        InputStream brokenAfterSomeBytes = new SequenceInputStream(new ByteArrayInputStream(copied),
            new InputStream() {
                @Override
                public int read() throws IOException {
                    copiedTo.addAll(filesHolding(tmpFiles, copied));
                    throw new IOException("Broken");
                }
            });

        Assertions.assertThrows(IOException.class, () -> TmpFile.create(brokenAfterSomeBytes));

        Assertions.assertFalse(copiedTo.isEmpty(), "The file copied to was not found");
        copiedTo.forEach(file -> Assertions.assertFalse(file.exists(), file + " was left"));
    }

    private static Set<File> filesHolding(File dir, byte[] content) {
        Set<File> files = new HashSet<>();
        File[] all = dir.listFiles(File::isFile);
        for (File file : all == null ? new File[0] : all) {
            try {
                // Only a file of the same size is read, so a large file of another process is not
                if (file.length() == content.length && Arrays.equals(Files.readAllBytes(file.toPath()), content)) {
                    files.add(file);
                }
            } catch (IOException e) {
                // Deleted or in use by another process
            }
        }
        return files;
    }
}