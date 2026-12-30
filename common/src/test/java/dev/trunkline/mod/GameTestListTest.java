package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * A GameTest class which a loader does not register is silently not run. The sources, the shared list
 * (GameTests.CLASSES, which NeoForge takes) and Fabric's entry points must name the same classes, and no test
 * from before the port may have gone.
 */
class GameTestListTest {
    private static final Path SOURCES = Path.of("src/gametest/java");
    private static final Path FABRIC = Path.of("../fabric/src/gametest/resources/fabric.mod.json");
    private static final Pattern TEST = Pattern.compile("(?m)^\\s*@GameTest\\b[^\\n]*\\n(?:\\s*@[^\\n]*\\n)*"
            + "\\s*public\\s+(?:static\\s+)?void\\s+(\\w+)\\s*\\(");

    @Test
    void bothLoadersRegisterEveryGameTestClass() throws IOException {
        var written = new TreeSet<String>();
        for (var file : sources()) {
            if (TEST.matcher(Files.readString(file)).find()) written.add(simpleName(file));
        }
        assertTrue(!written.isEmpty(), "no GameTest found");

        var list = Files.readString(SOURCES.resolve("dev/trunkline/gametest/GameTests.java"));
        var listed = Pattern.compile("(\\w+)\\.class").matcher(list).results().map(m -> m.group(1)).toList();
        assertEquals(written, Set.copyOf(listed), "GameTests.CLASSES");
        assertEquals(written.size(), listed.size(), "a class is listed twice");

        var entries = new TreeSet<String>();
        JsonParser.parseString(Files.readString(FABRIC)).getAsJsonObject().getAsJsonObject("entrypoints")
                .getAsJsonArray("fabric-gametest").forEach(entry -> {
                    var name = entry.getAsString();
                    entries.add(name.substring(name.lastIndexOf('.') + 1));
                });
        assertEquals(written, entries, "fabric-gametest entry points");
    }

    @Test
    void noGameTestFromBeforeThePortIsGone() throws IOException {
        var written = new TreeSet<String>();
        for (var file : sources()) {
            var matcher = TEST.matcher(Files.readString(file));
            while (matcher.find()) written.add((simpleName(file) + "." + matcher.group(1)).toLowerCase(java.util.Locale.ROOT));
        }
        var lost = Files.readAllLines(Path.of("src/gametest/resources/trunkline-baseline/tests.txt")).stream()
                .filter(line -> !line.isBlank() && !line.startsWith("#") && !written.contains(line)).toList();
        assertEquals("[]", lost.toString());
    }

    private static java.util.List<Path> sources() throws IOException {
        try (var files = Files.walk(SOURCES)) {
            return files.filter(file -> file.toString().endsWith(".java")).toList();
        }
    }

    private static String simpleName(Path file) {
        var name = file.getFileName().toString();
        return name.substring(0, name.length() - ".java".length());
    }
}
