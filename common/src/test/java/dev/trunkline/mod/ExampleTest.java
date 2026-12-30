package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** The example mod is only an example of the API if it needs nothing else of Trunkline. */
class ExampleTest {
    @Test
    void theExampleUsesOnlyThePublicApi() throws IOException {
        try (var files = Files.walk(Path.of("src/example/java"))) {
            var sources = files.filter(f -> f.toString().endsWith(".java")).toList();
            assertTrue(!sources.isEmpty(), "no example");
            for (var source : sources) {
                for (var line : Files.readAllLines(source)) {
                    assertTrue(!line.startsWith("import dev.trunkline.") || line.startsWith("import dev.trunkline.api."),
                            source + ": " + line);
                }
            }
        }
    }
}
