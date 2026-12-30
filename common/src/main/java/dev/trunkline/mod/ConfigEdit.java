package dev.trunkline.mod;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * config/trunkline.json as the settings screen changes it. Looking writes nothing; saving writes only the
 * settings which were changed and keeps every other key of the file. A file which cannot be parsed is never
 * written over.
 */
public final class ConfigEdit {
    public enum Kind {
        BOOLEAN, NUMBER, TEXT, LIST, CHOICE
    }

    public record Setting(String section, String key, Kind kind, JsonElement standard) {
        public String id() {
            return section + "." + key;
        }
    }

    /** What {@code network.backbone} may be set to. */
    public static final List<String> BACKBONE = List.of("limited", "off");

    private static final List<Setting> SETTINGS = list();

    private final Path file;
    private boolean readable = true;
    private JsonObject present;
    private final Map<Setting, JsonElement> changes = new LinkedHashMap<>();

    private ConfigEdit(Path file) {
        this.file = file;
    }

    /** Every setting of the file, in its order: taken from what a new file holds, so none can be missed. */
    public static List<Setting> settings() {
        return SETTINGS;
    }

    private static List<Setting> list() {
        var out = new ArrayList<Setting>();
        for (var section : new TrunklineConfig().json().entrySet()) {
            if (!section.getValue().isJsonObject()) continue;
            for (var entry : section.getValue().getAsJsonObject().entrySet()) {
                var value = entry.getValue();
                Kind kind;
                if (value.isJsonArray()) kind = Kind.LIST;
                else if (value.getAsJsonPrimitive().isBoolean()) kind = Kind.BOOLEAN;
                else if (value.getAsJsonPrimitive().isNumber()) kind = Kind.NUMBER;
                else if (section.getKey().equals("network") && entry.getKey().equals("backbone")) kind = Kind.CHOICE;
                else kind = Kind.TEXT;
                out.add(new Setting(section.getKey(), entry.getKey(), kind, value));
            }
        }
        return List.copyOf(out);
    }

    public static ConfigEdit open(Path file) {
        var edit = new ConfigEdit(file);
        try {
            edit.present = TrunklineConfig.effective(edit.parse());
        } catch (IOException | RuntimeException e) {
            TrunklineMod.LOG.warn("Cannot read {}", file, e);
            edit.readable = false;
            edit.present = new TrunklineConfig().json();
        }
        return edit;
    }

    /** The file's object; a new, empty file of this version if there is none. */
    private JsonObject parse() throws IOException {
        if (!Files.exists(file)) {
            var out = new JsonObject();
            out.addProperty("version", TrunklineConfig.VERSION);
            return out;
        }
        return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    public boolean readable() {
        return readable;
    }

    /** The value to show: the chosen one, else what the game reads from the file. */
    public JsonElement value(Setting setting) {
        var changed = changes.get(setting);
        return changed != null ? changed : present.getAsJsonObject(setting.section()).get(setting.key());
    }

    /** Chooses a value; false, and nothing changes, if the reader of the file would not take it. */
    public boolean set(Setting setting, JsonElement value) {
        if (!TrunklineConfig.accepts(setting.section(), setting.key(), value)) return false;
        if (value.equals(present.getAsJsonObject(setting.section()).get(setting.key()))) changes.remove(setting);
        else changes.put(setting, value.deepCopy());
        return true;
    }

    /** As {@link #set} for what was typed into a number's field. */
    public boolean setNumber(Setting setting, String typed) {
        try {
            return set(setting, new JsonPrimitive(Integer.parseInt(typed.trim())));
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public void reset(Setting setting) {
        set(setting, setting.standard().deepCopy());
    }

    public boolean isStandard(Setting setting) {
        return value(setting).equals(setting.standard());
    }

    public boolean dirty() {
        return !changes.isEmpty();
    }

    /** The smallest number the reader takes for this setting: -1 (no limit), 0 or 1. */
    public static int least(Setting setting) {
        for (int n = -1; n < 1; n++) {
            if (TrunklineConfig.accepts(setting.section(), setting.key(), new JsonPrimitive(n))) return n;
        }
        return 1;
    }

    /**
     * Writes the changed settings into the file as it is now, through a temporary file. Throws, writing nothing,
     * if the file cannot be read or written.
     */
    public void save() throws IOException {
        if (!readable) throw new IOException("the file cannot be parsed");
        if (changes.isEmpty()) return;
        JsonObject root;
        try {
            root = parse();
        } catch (RuntimeException e) {
            throw new IOException("the file cannot be parsed", e);
        }
        for (var change : changes.entrySet()) {
            var name = change.getKey().section();
            if (!(root.get(name) instanceof JsonObject)) root.add(name, new JsonObject());
            root.getAsJsonObject(name).add(change.getKey().key(), change.getValue());
        }
        var text = new GsonBuilder().setPrettyPrinting().serializeNulls().disableHtmlEscaping().create()
                .toJson(root) + "\n";
        // A link to a file elsewhere stays a link.
        var target = Files.exists(file) ? file.toRealPath() : file.toAbsolutePath();
        Files.createDirectories(target.getParent());
        var temporary = Files.createTempFile(target.getParent(), "trunkline", ".tmp");
        try {
            Files.writeString(temporary, text, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        present = TrunklineConfig.effective(root);
        changes.clear();
    }
}
