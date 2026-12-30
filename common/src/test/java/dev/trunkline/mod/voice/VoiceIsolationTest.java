package dev.trunkline.mod.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

/** The voice mod is optional: only the adapter package may name its classes, or be named. */
class VoiceIsolationTest {
    @Test
    void onlyTheAdapterTouchesTheVoiceMod() throws IOException {
        var sources = Path.of("src/main/java");
        var offenders = new ArrayList<String>();
        int adapters = 0;
        try (var files = Files.walk(sources)) {
            for (var file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                var name = sources.relativize(file).toString().replace('\\', '/');
                var text = Files.readString(file);
                if (name.startsWith("dev/trunkline/mod/voice/svc/")) adapters++;
                else if (text.contains("de.maxhenkel") || text.contains("mod.voice.svc")) offenders.add(name);
            }
        }
        assertTrue(adapters >= 2, "the adapter was not found");
        assertEquals("[]", offenders.toString());
    }
}
