package dev.trunkline.mod;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.trunkline.core.engine.NetLimits;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * config/trunkline.json. Missing values keep their defaults; a file that cannot be read is left alone and the
 * defaults are used. Quotas of -1 mean unlimited. A file without {@code "version"} is version 1; it is read as it
 * is and never rewritten.
 */
public final class TrunklineConfig {
    public static final class Racks {
        public boolean enabled = true;
        public int maxPerPlayer = 2;
        public int maxGlobal = 16;
        /** Network interfaces which may be connected to computers in one rack chunk. */
        public int maxInterfaces = 8;
        /** A rack stops loading after its owner has been away this long; 0 never. */
        public int offlineExpiryHours = 0;
        /** Dimensions where racks work; empty means all. */
        public List<String> dimensions = new ArrayList<>();
    }

    public static final class Registry {
        public List<String> tlds = new ArrayList<>(List.of("craft", "net", "mc"));
        public boolean allowNewTlds = false;
        public int quotaPerOwner = 8;
        /** Domains one computer, and all computers of one player, may have registered; -1 unlimited. */
        public int quotaPerComputer = 16;
        public int quotaPerPlayer = 32;
        /** Days of running-server time a domain lasts without renewal; 0 never expires. */
        public int leaseDays = 90;
        /** Domains the whole world may hold. */
        public int maxDomains = 4096;
        /** Helpers one domain's owner may delegate renewal or records to. */
        public int delegatesMax = 4;
        /**
         * The item a player uses on a registry node for one address credit, which a provider's second or larger
         * block of addresses costs; empty for none to be had.
         */
        public String creditItem = "minecraft:diamond";
    }

    public static final class Web {
        /** Search engine offered on the start page of phones, such as find.craft; empty for none. */
        public String searchEngine = "";
        /** Homepage suggested to phones; empty for none. */
        public String homepage = "";
        /** Also list registered sites on the start page of phones, as before; off so that no site is published. */
        public boolean listRegisteredSites = false;
        public boolean appsEnabled = true;
        public int maxAppsPerPhone = 16;
        public int maxNoticesPerPhone = 32;
        public int maxNoticesPerWorld = 8192;
        public int noticePollSeconds = 600;
        /** Notice and approval fetches phones may start in one tick, together. */
        public int phoneFetchesPerTick = 4;
    }

    public static final class Storage {
        /** Below this much free disk, new data is refused; updates are still written. 0 off. */
        public int reserveMB = 256;
        public boolean asyncSaves = true;
    }

    public static final class Network {
        /** limited (only across dimensions, within a budget) or off. */
        public String backbone = "limited";
        /** Limited backbone: bytes a tick between two dimensions, for one owner and for the world. */
        public int crossBytesPerTick = 16384;
        public int crossWorldBytesPerTick = 65536;
        /** Transit agreements a router may sell, and accept. */
        public int transitMax = 32;
        public int leasesPerBase = 16;
        public int statsSubjects = 512;
        public int simsMax = 2000;
    }

    public static final class Monitoring {
        /** Time measurements of {@code /trunkline stats}; counters are always kept. */
        public boolean enabled = true;
    }

    public static final class Fax {
        /** Faxes one number may send in a minute. */
        public int sendPerMinute = 6;
        public int arrivalsPerSecondWorld = 4;
        public int bookTextKiB = 256;
        public int worldTextKiB = 8192;
        public int maxBooks = 1024;
    }

    public static final class CableTap {
        /** Off: cable taps copy nothing, and say so. */
        public boolean enabled = true;
    }

    /** Broken devices which keep their state (internet contract section 14). */
    public static final class Devices {
        /** Days a record cleared by somebody else than its owner is kept for an operator. */
        public int keepClearedDays = 14;
        /** Broken devices waiting to be placed again, in the world and for one owner. */
        public int maxParked = 4096;
        public int maxParkedPerOwner = 256;
    }

    /** The version of a new file. */
    public static final int VERSION = 2;

    /** As read; 1 for a file which has none. */
    public int version = 1;
    public final Web web = new Web();
    public final Storage storage = new Storage();
    public final Network network = new Network();
    public final Monitoring stats = new Monitoring();
    public final Fax fax = new Fax();
    public final Devices devices = new Devices();
    public final CableTap tap = new CableTap();
    public final NetLimits limits = new NetLimits();

    {
        // A plain engine shares no capacity; a game does, unless its settings say otherwise.
        limits.sharedCapacity = true;
    }
    public final Racks racks = new Racks();
    public final Registry registry = new Registry();

    private static final Pattern HOST = Pattern.compile("(?=.{3,100}$)[a-z0-9-]+(\\.[a-z0-9-]+)+");
    private static final Pattern TLD = Pattern.compile("[a-z0-9-]{1,63}");
    private static final Pattern ITEM = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Set<String> BACKBONE_MODES = Set.of("limited", "off");

    public static TrunklineConfig load(Path file) {
        var config = new TrunklineConfig();
        try {
            if (Files.exists(file)) {
                config.read(JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject());
            } else {
                config.version = VERSION;
                Files.createDirectories(file.getParent());
                Files.writeString(file, config.write(), StandardCharsets.UTF_8);
            }
        } catch (IOException | RuntimeException e) {
            TrunklineMod.LOG.error("Could not use {}, running with default settings", file, e);
            return new TrunklineConfig();
        }
        return config;
    }

    /** The settings the game would use for a file holding {@code root}, in the shape of a file. */
    static JsonObject effective(JsonObject root) {
        var config = new TrunklineConfig();
        config.read(root);
        return config.json();
    }

    /** Whether the reader takes {@code value} for this setting, rather than keeping the default. */
    static boolean accepts(String section, String key, JsonElement value) {
        try {
            var target = TrunklineConfig.class.getField(section).get(new TrunklineConfig());
            set(target, target.getClass().getField(key), section + "." + key, value);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private void read(JsonObject root) {
        for (var key : root.keySet()) {
            if (key.equals("version") && root.get(key).isJsonPrimitive() && root.getAsJsonPrimitive(key).isNumber()) {
                version = root.get(key).getAsInt();
                continue;
            }
            if (!root.get(key).isJsonObject()) {
                TrunklineMod.LOG.warn("Ignoring unusable setting {}: {}", key, root.get(key));
                continue;
            }
            var section = root.getAsJsonObject(key);
            switch (key) {
                case "limits" -> fields(limits, key, section);
                case "racks" -> fields(racks, key, section);
                case "registry" -> fields(registry, key, section);
                case "web" -> fields(web, key, section);
                case "storage" -> fields(storage, key, section);
                case "network" -> fields(network, key, section);
                case "stats" -> fields(stats, key, section);
                case "fax" -> fields(fax, key, section);
                case "devices" -> fields(devices, key, section);
                case "tap" -> fields(tap, key, section);
                default -> TrunklineMod.LOG.warn("Unknown setting {}", key);
            }
        }
    }

    private static void fields(Object target, String section, JsonObject values) {
        for (var entry : values.entrySet()) {
            var name = section + "." + entry.getKey();
            try {
                var field = target.getClass().getField(entry.getKey());
                if (Modifier.isStatic(field.getModifiers())) throw new NoSuchFieldException();
                set(target, field, name, entry.getValue());
            } catch (NoSuchFieldException e) {
                TrunklineMod.LOG.warn("Unknown setting {}", name);
            } catch (IllegalAccessException | RuntimeException e) {
                TrunklineMod.LOG.warn("Ignoring unusable setting {}: {}", name, entry.getValue());
            }
        }
    }

    private static void set(Object target, Field field, String name, JsonElement value) throws IllegalAccessException {
        var type = field.getType();
        if (type == boolean.class) {
            if (!value.getAsJsonPrimitive().isBoolean()) throw new IllegalArgumentException();
            field.setBoolean(target, value.getAsBoolean());
        } else if (type == int.class) {
            int number = value.getAsBigDecimal().intValueExact();
            // Network limits must be positive; the old quotas may be 0 (none) or -1 (unlimited); newer ones, 0.
            int minimum = target instanceof NetLimits ? 1 : target instanceof Racks || target instanceof Registry ? -1 : 0;
            if (name.equals("registry.leaseDays") || name.equals("registry.maxDomains")
                    || name.equals("registry.delegatesMax")) minimum = 0;
            if (number < minimum) throw new IllegalArgumentException();
            field.setInt(target, number);
        } else if (type == String.class) {
            var text = value.getAsString();
            if (name.equals("network.backbone")) {
                if (!BACKBONE_MODES.contains(text)) throw new IllegalArgumentException();
            } else if (name.equals("registry.creditItem")) {
                if (!text.isEmpty() && !ITEM.matcher(text).matches()) throw new IllegalArgumentException();
            } else if (!text.isEmpty() && !HOST.matcher(text).matches()) {
                throw new IllegalArgumentException();
            }
            field.set(target, text);
        } else {
            var strings = new ArrayList<String>();
            for (var element : value.getAsJsonArray()) {
                var text = element.getAsString();
                if (name.equals("registry.tlds") && !TLD.matcher(text).matches()) throw new IllegalArgumentException();
                strings.add(text);
            }
            field.set(target, strings);
        }
    }

    private String write() {
        return new GsonBuilder().setPrettyPrinting().create().toJson(json()) + "\n";
    }

    /** Every setting with its present value, section by section; a new file is this. */
    JsonObject json() {
        var root = new JsonObject();
        root.addProperty("version", VERSION);
        root.add("limits", object(limits));
        root.add("racks", object(racks));
        root.add("registry", object(registry));
        root.add("web", object(web));
        root.add("storage", object(storage));
        root.add("network", object(network));
        root.add("stats", object(stats));
        root.add("fax", object(fax));
        root.add("devices", object(devices));
        root.add("tap", object(tap));
        return root;
    }

    private static JsonObject object(Object source) {
        var out = new JsonObject();
        for (var field : source.getClass().getFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            try {
                var value = field.get(source);
                switch (value) {
                    case Boolean b -> out.addProperty(field.getName(), b);
                    case Number n -> out.addProperty(field.getName(), n);
                    case String text -> out.addProperty(field.getName(), text);
                    case List<?> list -> {
                        var array = new JsonArray();
                        list.forEach(e -> array.add((String) e));
                        out.add(field.getName(), array);
                    }
                    default -> throw new IllegalStateException("unsupported setting " + field.getName());
                }
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        return out;
    }
}
