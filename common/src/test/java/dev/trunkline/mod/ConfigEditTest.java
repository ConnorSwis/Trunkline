package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigEditTest {
    @TempDir
    Path dir;

    private Path file() {
        return dir.resolve("trunkline.json");
    }

    private Path written(String text) throws IOException {
        Files.writeString(file(), text);
        return file();
    }

    private static ConfigEdit.Setting setting(String id) {
        return ConfigEdit.settings().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }

    private JsonObject saved() throws IOException {
        return JsonParser.parseString(Files.readString(file())).getAsJsonObject();
    }

    @Test
    void lookingNeverWritesOrCreates() throws IOException {
        var edit = ConfigEdit.open(dir.resolve("none/trunkline.json"));
        assertTrue(edit.readable());
        assertEquals(90, edit.value(setting("registry.leaseDays")).getAsInt());
        edit.save();
        assertFalse(Files.exists(dir.resolve("none")));

        var text = "{\"racks\":{\"maxPerPlayer\":5}}";
        var open = ConfigEdit.open(written(text));
        assertEquals(5, open.value(setting("racks.maxPerPlayer")).getAsInt());
        open.save();
        assertEquals(text, Files.readString(file()));
    }

    @Test
    void savingWritesOnlyWhatChangedAndKeepsEveryOtherKey() throws IOException {
        var edit = ConfigEdit.open(written("""
                {"surprise":{"a":null},"note":"<keep>",
                 "racks":{"maxPerPlayer":5,"mystery":[1],"maxGlobal":-7},"limits":{"ttl":32}}"""));
        assertTrue(edit.set(setting("racks.enabled"), new JsonPrimitive(false)));
        assertTrue(edit.setNumber(setting("limits.copperRun"), " 100 "));
        var tlds = new JsonArray();
        tlds.add("lan");
        assertTrue(edit.set(setting("registry.tlds"), tlds));
        edit.save();
        assertFalse(edit.dirty());
        assertEquals(JsonParser.parseString("""
                {"surprise":{"a":null},"note":"<keep>",
                 "racks":{"maxPerPlayer":5,"mystery":[1],"maxGlobal":-7,"enabled":false},
                 "limits":{"ttl":32,"copperRun":100},"registry":{"tlds":["lan"]}}"""), saved());
        assertEquals(100, TrunklineConfig.load(file()).limits.copperRun);
        try (var left = Files.list(dir)) {
            assertEquals(1, left.count(), "no temporary file is left");
        }
    }

    @Test
    void aNewFileHoldsTheVersionAndTheChangeAlone() throws IOException {
        var edit = ConfigEdit.open(file());
        edit.set(setting("tap.enabled"), new JsonPrimitive(false));
        edit.save();
        assertEquals(JsonParser.parseString("{\"version\":2,\"tap\":{\"enabled\":false}}"), saved());
    }

    @Test
    void aValueChangedBackIsNoChange() throws IOException {
        var edit = ConfigEdit.open(written("{}"));
        edit.set(setting("limits.ttl"), new JsonPrimitive(9));
        edit.set(setting("limits.ttl"), new JsonPrimitive(32));
        assertFalse(edit.dirty());
    }

    @Test
    void aFileWhichCannotBeParsedIsLeftAlone() throws IOException {
        for (var bad : List.of("{ nonsense", "", "[1]")) {
            var edit = ConfigEdit.open(written(bad));
            assertFalse(edit.readable(), bad);
            edit.set(setting("tap.enabled"), new JsonPrimitive(false));
            assertThrows(IOException.class, edit::save);
            assertEquals(bad, Files.readString(file()));
        }
        // Spoiled between opening and saving.
        var edit = ConfigEdit.open(written("{}"));
        edit.set(setting("tap.enabled"), new JsonPrimitive(false));
        written("{ nonsense");
        assertThrows(IOException.class, edit::save);
        assertEquals("{ nonsense", Files.readString(file()));
    }

    @Test
    void valuesTheReaderWouldNotTakeAreRefused() {
        var edit = ConfigEdit.open(file());
        assertFalse(edit.setNumber(setting("limits.ttl"), "0"));
        assertFalse(edit.setNumber(setting("limits.ttl"), "many"));
        assertFalse(edit.setNumber(setting("limits.ttl"), "1.5"));
        assertFalse(edit.setNumber(setting("racks.maxGlobal"), "-2"));
        assertFalse(edit.set(setting("network.backbone"), new JsonPrimitive("fast")));
        assertFalse(edit.set(setting("web.homepage"), new JsonPrimitive("Not A Host")));
        assertFalse(edit.set(setting("registry.creditItem"), new JsonPrimitive("diamond")));
        var bad = new JsonArray();
        bad.add("No Good");
        assertFalse(edit.set(setting("registry.tlds"), bad));
        assertFalse(edit.dirty());
        assertTrue(edit.setNumber(setting("racks.maxGlobal"), "-1"));
        assertEquals(-1, ConfigEdit.least(setting("racks.maxGlobal")));
        assertEquals(0, ConfigEdit.least(setting("fax.maxBooks")));
        assertEquals(1, ConfigEdit.least(setting("limits.ttl")));
        for (var option : ConfigEdit.BACKBONE) {
            assertTrue(edit.set(setting("network.backbone"), new JsonPrimitive(option)), option);
        }
    }

    @Test
    void resetGoesBackToTheDefault() throws IOException {
        var edit = ConfigEdit.open(written("{\"racks\":{\"maxPerPlayer\":5}}"));
        var racks = setting("racks.maxPerPlayer");
        assertFalse(edit.isStandard(racks));
        edit.reset(racks);
        assertTrue(edit.isStandard(racks));
        edit.save();
        assertEquals(2, saved().getAsJsonObject("racks").get("maxPerPlayer").getAsInt());
    }

    @Test
    void everyFieldOfTheConfigurationIsASetting() throws ReflectiveOperationException {
        var expected = new ArrayList<String>();
        var config = new TrunklineConfig();
        for (var section : TrunklineConfig.class.getFields()) {
            if (Modifier.isStatic(section.getModifiers()) || section.getType().isPrimitive()) continue;
            for (var field : section.get(config).getClass().getFields()) {
                if (!Modifier.isStatic(field.getModifiers())) expected.add(section.getName() + "." + field.getName());
            }
        }
        assertEquals(expected.stream().sorted().toList(),
                ConfigEdit.settings().stream().map(ConfigEdit.Setting::id).sorted().toList());
    }

    @Test
    void everySettingHasANameAndADescription() throws IOException {
        try (var stream = ConfigEditTest.class.getResourceAsStream("/assets/trunkline/lang/en_us.json")) {
            var lang = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            var missing = new ArrayList<String>();
            for (var setting : ConfigEdit.settings()) {
                for (var key : List.of("gui.trunkline.config.set." + setting.id(),
                        "gui.trunkline.config.set." + setting.id() + ".tip",
                        "gui.trunkline.config.section." + setting.section())) {
                    if (!lang.has(key)) missing.add(key);
                }
            }
            assertEquals(List.of(), missing);
        }
    }
}
