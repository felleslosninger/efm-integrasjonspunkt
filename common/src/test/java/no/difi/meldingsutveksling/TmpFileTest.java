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
import java.util.HashSet;
import java.util.Set;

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
        tmpFiles.mkdirs();
        Set<String> before = Set.of(tmpFiles.list());
        Set<File> createdWhileCopying = new HashSet<>();
        InputStream brokenAfterSomeBytes = new SequenceInputStream(new ByteArrayInputStream(new byte[10_000]),
            new InputStream() {
                @Override
                public int read() throws IOException {
                    // Only files created since the copying started, since other processes may use the folder too
                    for (String name : tmpFiles.list()) {
                        if (!before.contains(name)) {
                            createdWhileCopying.add(new File(tmpFiles, name));
                        }
                    }
                    throw new IOException("Broken");
                }
            });

        Assertions.assertThrows(IOException.class, () -> TmpFile.create(brokenAfterSomeBytes));

        Assertions.assertFalse(createdWhileCopying.isEmpty(), "The file copied to was not found");
        createdWhileCopying.forEach(file -> Assertions.assertFalse(file.exists(), file + " was left"));
    }
}