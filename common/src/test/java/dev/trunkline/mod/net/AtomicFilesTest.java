package dev.trunkline.mod.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AtomicFilesTest {
    @Test
    void everyDamagedFileIsKeptAside(@TempDir Path dir) throws IOException {
        var file = dir.resolve("trunkline.dat");
        Files.write(file, new byte[] { 1 });
        var first = AtomicFiles.keepAside(file);
        Files.write(file, new byte[] { 2 });
        var second = AtomicFiles.keepAside(file);
        assertArrayEquals(new byte[] { 1 }, Files.readAllBytes(first));
        assertArrayEquals(new byte[] { 2 }, Files.readAllBytes(second));
    }

    @Test
    void theSameDamageIsCopiedOnce(@TempDir Path dir) throws IOException {
        var file = dir.resolve("trunkline.dat");
        Files.write(file, new byte[] { 1 });
        assertEquals(AtomicFiles.keepAside(file), AtomicFiles.keepAside(file));
    }
}
