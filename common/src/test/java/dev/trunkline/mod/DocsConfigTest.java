package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** docs/CONFIGURATION.md lists exactly the settings of config/trunkline.json, with their defaults. */
class DocsConfigTest {
    @TempDir
    Path dir;

    @Test
    void documentedSettingsMatchTheFile() throws IOException {
        var file = dir.resolve("trunkline.json");
        TrunklineConfig.load(file);
        var actual = new TreeMap<String, String>();
        var root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        assertEquals(TrunklineConfig.VERSION, root.remove("version").getAsInt(), "the version of a new file");
        for (var section : root.entrySet()) {
            for (var entry : section.getValue().getAsJsonObject().entrySet()) {
                actual.put(section.getKey() + "." + entry.getKey(), entry.getValue().toString());
            }
        }
        var documented = new TreeMap<String, String>();
        var row = Pattern.compile("(?m)^\\| `((?:limits|racks|registry|web|storage|network|stats|fax|commerce|devices|tap)\\.\\w+)` \\| `([^`]*)` \\|")
                .matcher(Files.readString(Path.of(System.getProperty("trunkline.configurationDoc", "../docs/CONFIGURATION.md"))));
        while (row.find()) documented.put(row.group(1), row.group(2));
        assertEquals(actual, documented);
    }
}
