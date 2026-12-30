package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Other mods build on {@code dev.trunkline.api}. Its sources (comments and layout apart) are what they were in
 * the Fabric mod before the port, and ManifestGameTests looks at every type of it.
 */
class PublicApiSourceTest {
    private static final Path API = Path.of("src/main/java/dev/trunkline/api");

    @Test
    void theApiIsWhatItWasBeforeThePort() throws IOException, NoSuchAlgorithmException {
        var expected = new TreeMap<String, String>();
        for (var line : Files.readAllLines(Path.of("src/test/resources/baseline/api-sources.txt"))) {
            if (line.isBlank() || line.startsWith("#")) continue;
            var parts = line.split(" ");
            expected.put(parts[0], parts[1]);
        }
        assertTrue(!expected.isEmpty(), "empty baseline");
        for (var entry : expected.entrySet()) {
            var code = Files.readString(API.resolve(entry.getKey()))
                    .replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\n]*", "").replaceAll("\\s+", " ").strip();
            var hash = HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8)));
            assertEquals(entry.getValue(), hash, entry.getKey() + " changed; a public API change is a decision of its "
                    + "own, record it in the baseline with it");
        }
    }

    @Test
    void theApiManifestCoversEveryType() throws IOException {
        var manifest = Files.readString(Path.of("src/gametest/java/dev/trunkline/gametest/ManifestGameTests.java"));
        try (var files = Files.list(API)) {
            var types = files.map(file -> file.getFileName().toString())
                    .filter(name -> name.endsWith(".java") && !name.equals("package-info.java")).toList();
            assertTrue(!types.isEmpty(), "no API");
            for (var file : types) {
                var type = file.substring(0, file.length() - ".java".length());
                assertTrue(manifest.contains(" " + type + ".class") || manifest.contains("(" + type + ".class"),
                        type + " is missing from ManifestGameTests.API");
            }
        }
    }
}
