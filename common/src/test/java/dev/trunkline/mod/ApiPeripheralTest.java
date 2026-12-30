package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dan200.computercraft.api.lua.LuaFunction;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** The API reference lists exactly the methods of every peripheral (docs/api, generated to api.json). */
class ApiPeripheralTest {
    private static final String MOD = "dev.trunkline.mod.";
    /** Reference name to the classes which give a computer its methods. */
    private static final Map<String, List<String>> TYPES = new LinkedHashMap<>();

    static {
        TYPES.put("trunkline_nic", List.of("peripheral.NicPeripheral", "upgrade.NicUpgradePeripheral"));
        TYPES.put("trunkline_switch", List.of("peripheral.SwitchPeripheral"));
        TYPES.put("trunkline_router", List.of("peripheral.RouterPeripheral"));
        TYPES.put("trunkline_registry", List.of("peripheral.RegistryPeripheral"));
        TYPES.put("trunkline_rack", List.of("peripheral.RackPeripheral"));
        TYPES.put("trunkline_access_point", List.of("peripheral.RadioPeripheral"));
        TYPES.put("trunkline_tower", List.of("peripheral.RadioPeripheral"));
        TYPES.put("trunkline_backbone", List.of("peripheral.BackbonePeripheral"));
        TYPES.put("trunkline_phone", List.of("peripheral.PhonePeripheral"));
        TYPES.put("trunkline_fax", List.of("peripheral.FaxPeripheral"));
        TYPES.put("trunkline_locker", List.of("locker.LockerPeripheral"));
        TYPES.put("trunkline_tap", List.of("tap.TapPeripheral"));
        TYPES.put("trunkline_relay", List.of("relay.RelayPeripheral"));
        TYPES.put("trunkline_lamp", List.of("lamp.LampPeripheral"));
        // A global which only exists in game, so the Lua test cannot load it.
        TYPES.put("trunkline_sim", List.of("cell.SimDriveApi"));
    }

    /** Files with @LuaFunction which need no entry: the shared bases, and an API without a name. */
    private static final Set<String> OTHER = Set.of("DevicePeripheral.java", "StationPeripheral.java",
            "RouterDevices.java", "RouterNetwork.java", "ComputerApis.java");

    private static JsonObject api() throws IOException {
        return JsonParser.parseString(Files.readString(Path.of(System.getProperty("trunkline.apiJson"))))
                .getAsJsonObject();
    }

    private static TreeSet<String> methods(String type) throws ClassNotFoundException {
        var out = new TreeSet<String>();
        for (var name : TYPES.get(type)) {
            for (var method : Class.forName(MOD + name, false, ApiPeripheralTest.class.getClassLoader()).getMethods()) {
                var lua = method.getAnnotation(LuaFunction.class);
                if (lua == null) continue;
                if (lua.value().length == 0) out.add(method.getName());
                else out.addAll(List.of(lua.value()));
            }
        }
        return out;
    }

    private static void documented(Map<String, JsonObject> classes, String name, Set<String> into) {
        var cls = classes.get(name);
        for (var parent : cls.getAsJsonArray("parents")) documented(classes, parent.getAsString(), into);
        for (var function : cls.getAsJsonArray("functions")) into.add(function.getAsJsonObject().get("name").getAsString());
    }

    @Test
    void documentedMethodsMatchTheAnnotations() throws Exception {
        var api = api();
        var classes = new HashMap<String, JsonObject>();
        var entries = new HashMap<String, JsonObject>();
        for (var element : api.getAsJsonArray("entries")) {
            var entry = element.getAsJsonObject();
            var kind = entry.get("kind").getAsString();
            if (kind.equals("peripheral") || kind.equals("global")) entries.put(entry.get("name").getAsString(), entry);
            for (var cls : entry.getAsJsonArray("classes")) {
                classes.put(cls.getAsJsonObject().get("name").getAsString(), cls.getAsJsonObject());
            }
        }
        var later = new TreeSet<String>();
        for (var list : api.getAsJsonObject("notCovered").entrySet()) {
            for (var kind : list.getValue().getAsJsonObject().entrySet()) {
                if (!kind.getKey().equals("peripheral") && !kind.getKey().equals("global")) continue;
                for (var name : (JsonArray) kind.getValue()) later.add(name.getAsString());
            }
        }
        var faults = new ArrayList<String>();
        for (var type : TYPES.keySet()) {
            var entry = entries.get(type);
            if (entry == null) {
                if (!later.contains(type)) faults.add(type + " is not documented and not in pending.txt");
                continue;
            }
            if (!classes.containsKey(type)) {
                faults.add(type + " has no class of its own name");
                continue;
            }
            var listed = new TreeSet<String>();
            documented(classes, type, listed);
            var actual = methods(type);
            for (var name : actual) if (!listed.contains(name)) faults.add(type + "." + name + " is not documented");
            for (var name : listed) if (!actual.contains(name)) faults.add(type + "." + name + " does not exist");
        }
        assertEquals("", String.join("\n", faults));
    }

    @Test
    void everyClassWithLuaFunctionsIsKnown() throws IOException {
        var known = new TreeSet<String>(OTHER);
        TYPES.values().forEach(list -> list.forEach(c -> known.add(c.substring(c.lastIndexOf('.') + 1) + ".java")));
        var unknown = new ArrayList<String>();
        try (var files = Files.walk(Path.of(System.getProperty("trunkline.javaSources")))) {
            for (var file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                var name = file.getFileName().toString();
                if (!known.contains(name) && Files.readString(file).contains("@LuaFunction")) unknown.add(name);
            }
        }
        assertEquals(List.of(), unknown, "add these to TYPES and to docs/api");
    }
}
