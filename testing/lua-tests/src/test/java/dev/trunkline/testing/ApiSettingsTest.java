package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.trunkline.luabridge.TrunklineLuaApi;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The settings files of the API reference (api.json) against the programs which read and write them
 * (support/apisettings.lua): the keys, the types of what is written, and the stated defaults.
 */
class ApiSettingsTest {
    private static final Map<String, JsonObject> classes = new LinkedHashMap<>();
    private static final Map<String, String> aliases = new LinkedHashMap<>();
    private static LuaNode node;

    @BeforeAll
    static void run() throws IOException {
        var api = LuaWorld.modRom().resolve("../../../../../../../../docs/api/generated/api.json").normalize();
        for (var entry : JsonParser.parseString(Files.readString(api)).getAsJsonObject().getAsJsonArray("entries")) {
            for (var cls : entry.getAsJsonObject().getAsJsonArray("classes")) {
                classes.put(cls.getAsJsonObject().get("name").getAsString(), cls.getAsJsonObject());
            }
            for (var alias : entry.getAsJsonObject().getAsJsonArray("aliases")) {
                var one = alias.getAsJsonObject();
                aliases.put(one.get("name").getAsString(), one.get("type").getAsString());
            }
        }
        try (var world = new LuaWorld(LuaWorld.exampleRom())) {
            node = world.computer(1).addApi(new TrunklineLuaApi())
                    .run(PureLuaTest.resource("support/apisettings.lua"));
            world.runPrograms(Duration.ofSeconds(60));
        }
        assertNull(node.failure());
    }

    private static Map<String, JsonObject> fields(String cls) {
        var out = new LinkedHashMap<String, JsonObject>();
        assertTrue(classes.containsKey(cls), "no class " + cls);
        for (var field : classes.get(cls).getAsJsonArray("fields")) {
            out.put(field.getAsJsonObject().get("name").getAsString(), field.getAsJsonObject());
        }
        return out;
    }

    private static Set<String> words(String key) {
        var value = (String) node.value(key);
        assertTrue(value != null, "the program never got to " + key + "; " + node.value("lastFailure"));
        return new TreeSet<>(value.isEmpty() ? List.of() : List.of(value.split(" ")));
    }

    private static JsonElement json(String key) {
        var value = (String) node.value(key);
        assertTrue(value != null, "the program never got to " + key + "; " + node.value("lastFailure"));
        return JsonParser.parseString(value);
    }

    /** The keys a program asks a file for are the fields of its class, apart from those only code can give. */
    private static void reads(String read, String cls, String... onlyFromCode) {
        var asked = words("read." + read);
        asked.removeAll(Set.of(onlyFromCode));
        assertEquals(new TreeSet<>(fields(cls).keySet()), asked, cls + " against what is read");
    }

    @Test
    void whatIsReadIsDocumented() {
        reads("webd", "trunkline.cfg.Webd");
        // handlers are functions: a file cannot hold them.
        reads("site", "trunkline.cfg.Site", "handlers");
        assertEquals(Set.of("per", "requests"), words("read.webd.rate"));
        reads("dnsd", "trunkline.cfg.Dnsd");
        assertEquals(Set.of("per", "queries"), words("read.dnsd.rate"));
        reads("certd", "trunkline.cfg.Certd");
        assertEquals("ca.mc", node.value("certd.host"));
        reads("eventd", "trunkline.cfg.Eventd");
        reads("trunkline", "trunkline.cfg.Trunkline");
        reads("autoRenew", "trunkline.cfg.AutoRenew");
        reads("sim", "trunkline.cfg.Sim");
    }

    @Test
    void theChatServerTakesWhatIsDocumented() {
        var settable = new TreeSet<>(json("ircd.defaults").getAsJsonObject().keySet());
        // Named beside the defaults in ircserver.new.
        settable.addAll(List.of("motd", "password", "opers"));
        assertEquals(new TreeSet<>(fields("trunkline.cfg.Ircd").keySet()), settable);
        var named = words("ircd.named");
        // The program sets these itself.
        named.removeAll(List.of("log", "members"));
        named.removeAll(settable);
        assertEquals(Set.of(), named, "read by the chat server and documented nowhere");
    }

    private static void says(String cls, String field, String text) {
        var doc = fields(cls).get(field).get("doc").getAsString();
        assertTrue(doc.contains("Default") && doc.contains(text), cls + "." + field + " does not state " + text
                + ": " + doc);
    }

    @Test
    void theStatedDefaultsAreTheDefaults() {
        var webd = json("default.webd").getAsJsonObject();
        says("trunkline.cfg.Webd", "port", webd.get("port").getAsString());
        says("trunkline.cfg.Webd", "securePort", webd.get("securePort").getAsString());
        says("trunkline.cfg.Webd", "log", webd.get("log").getAsString());
        var rate = webd.getAsJsonArray("rate");
        says("trunkline.cfg.Webd", "rate", rate.get(0).getAsInt() + " in " + rate.get(1).getAsInt() + " s");
        says("trunkline.cfg.Site", "root", "/" + webd.get("root").getAsString());
        assertEquals(false, webd.get("secure").getAsBoolean());
        says("trunkline.cfg.Site", "secure", "false");
        assertEquals(false, webd.get("redirect").getAsBoolean());
        says("trunkline.cfg.Site", "redirect", "false");

        var dnsd = json("default.dnsd").getAsJsonObject();
        says("trunkline.cfg.Dnsd", "port", dnsd.get("port").getAsString());
        assertEquals(true, dnsd.get("recursive").getAsBoolean());
        says("trunkline.cfg.Dnsd", "recursive", "true");
        says("trunkline.cfg.Dnsd", "roots", dnsd.getAsJsonArray("roots").get(0).getAsString());
        says("trunkline.cfg.Dnsd", "log", dnsd.get("log").getAsString());
        var queries = dnsd.getAsJsonArray("rate");
        says("trunkline.cfg.Dnsd", "rate", queries.get(0).getAsInt() + " in " + queries.get(1).getAsInt() + " s");

        var ircd = json("default.ircd").getAsJsonObject();
        says("trunkline.cfg.Ircd", "port", ircd.get("port").getAsString());
        says("trunkline.cfg.Ircd", "data", ircd.get("data").getAsString());
        for (var entry : json("ircd.defaults").getAsJsonObject().entrySet()) {
            if (Set.of("name", "port", "data").contains(entry.getKey())) continue;
            says("trunkline.cfg.Ircd", entry.getKey(), entry.getValue().getAsString());
        }

        var renew = json("default.autoRenew").getAsJsonObject();
        for (var key : List.of("domains", "certificates")) {
            assertEquals(true, renew.get(key).getAsBoolean());
            says("trunkline.cfg.AutoRenew", key, "true");
        }
    }

    /** A server's file has the fields its programs name, and states the defaults which they fill in. */
    private static void serverFile(String file, String cls, Set<String> named, String... tenantKeys) {
        var documented = new TreeSet<>(fields(cls).keySet());
        var used = words("named." + file);
        var defaults = json("default." + file).getAsJsonObject();
        used.addAll(defaults.keySet());
        used.addAll(List.of(tenantKeys));
        used.removeAll(named);
        assertEquals(documented, used, cls + " against what the programs name");
        for (var entry : defaults.entrySet()) {
            var value = entry.getValue();
            if (!value.isJsonPrimitive() || value.getAsString().isEmpty() || entry.getKey().equals("iterations")) {
                continue;
            }
            says(cls, entry.getKey(), value.getAsString());
        }
    }

    @Test
    void theServerFilesAreDocumented() {
        serverFile("maild", "trunkline.cfg.Maild", Set.of());
        serverFile("membersd", "trunkline.cfg.Membersd", Set.of());
        serverFile("pbxd", "trunkline.cfg.Pbxd", Set.of());
        serverFile("printd", "trunkline.cfg.Printd", Set.of());
        // Read by the tenants module, which the host is built on.
        serverFile("hostd", "trunkline.cfg.Hostd", Set.of(), "days", "members", "signInWith");
        // Written by `desk` and read for the desk's own sections and pages.
        assertEquals("true", node.value("desk.saved"));
        serverFile("desk", "trunkline.cfg.Desk", Set.of(), "title", "routerPassword");
    }

    @Test
    void linksArePairsAndAtMostEight() {
        assertEquals("string[][]", aliases.get("trunkline.cfg.Links"));
        var links = json("links").getAsJsonArray();
        assertEquals(8, links.size());
        assertEquals("Map", links.get(0).getAsJsonArray().get(0).getAsString());
        assertEquals("L1", links.get(1).getAsJsonArray().get(0).getAsString(), "only pairs count");
    }

    /** Checks a written value against a type, noting the fields met by class. */
    private static void check(String at, JsonElement value, String type, Map<String, Set<String>> met,
            List<String> faults) {
        type = aliases.getOrDefault(type, type);
        if (type.contains("|") && !type.startsWith("table<")) {
            for (var one : type.split("\\|")) {
                var trial = new ArrayList<String>();
                check(at, value, one, met, trial);
                if (trial.isEmpty()) return;
            }
            faults.add(at + " is no " + type + ": " + value);
        } else if (type.endsWith("[]")) {
            // An empty Lua table is written as {}.
            if (value.isJsonObject() && value.getAsJsonObject().isEmpty()) return;
            if (!value.isJsonArray()) {
                faults.add(at + " is no " + type + ": " + value);
                return;
            }
            var element = type.substring(0, type.length() - 2);
            value.getAsJsonArray().forEach(each -> check(at + "[]", each, element, met, faults));
        } else if (type.startsWith("table<")) {
            var element = type.substring(type.indexOf(',') + 1, type.length() - 1).strip();
            value.getAsJsonObject().asMap()
                    .forEach((key, each) -> check(at + "." + key, each, element, met, faults));
        } else if (classes.containsKey(type)) {
            if (!value.isJsonObject()) {
                faults.add(at + " is no " + type + ": " + value);
                return;
            }
            var fields = fields(type);
            var table = value.getAsJsonObject();
            var seen = met.computeIfAbsent(type, k -> new TreeSet<>());
            for (var each : table.entrySet()) {
                var field = fields.get(each.getKey());
                if (field == null) {
                    faults.add(at + ": " + type + " has no field " + each.getKey());
                    continue;
                }
                seen.add(each.getKey());
                check(at + "." + each.getKey(), each.getValue(), field.get("type").getAsString(), met, faults);
            }
            var kind = type;
            fields.forEach((name, field) -> {
                if (!field.get("optional").getAsBoolean() && !table.has(name)) {
                    faults.add(at + ": " + kind + "." + name + " is missing");
                }
            });
        } else if (!type.equals("table")) {
            var primitive = value.isJsonPrimitive() ? value.getAsJsonPrimitive() : null;
            var good = primitive != null && switch (type) {
                case "string" -> primitive.isString();
                case "boolean" -> primitive.isBoolean();
                case "integer" -> primitive.isNumber() && primitive.getAsDouble() % 1 == 0;
                case "number" -> primitive.isNumber();
                default -> false;
            };
            if (!good) faults.add(at + " is no " + type + ": " + value);
        }
    }

    @Test
    void whatIsWrittenIsDocumented() {
        var met = new LinkedHashMap<String, Set<String>>();
        var faults = new ArrayList<String>();
        check("certsign.cfg", json("wrote.certsign"), "trunkline.cfg.CertSign", met, faults);
        check("service.cfg", json("wrote.service"), "trunkline.service.Config", met, faults);
        check("hooks.cfg", json("wrote.hooks"), "trunkline.hooks.Subscriber[]", met, faults);
        check("pkg.cfg", json("wrote.pkg"), "trunkline.pkg.Record", met, faults);
        check("sim.cfg", json("wrote.sim"), "trunkline.cfg.Sim", met, faults);
        check("site.cfg", json("wrote.site"), "trunkline.cfg.SiteTool", met, faults);
        check("webd.cfg", json("wrote.webd"), "trunkline.cfg.Webd", met, faults);
        assertEquals("", String.join("\n", faults));
        // The other way: each field of a file which only programs write was written by one.
        var never = new ArrayList<String>();
        for (var cls : List.of("trunkline.cfg.CertSign", "trunkline.cfg.Delegation", "trunkline.service.Config",
                "trunkline.service.Entry", "trunkline.hooks.Subscriber", "trunkline.pkg.Record",
                "trunkline.pkg.Installed", "trunkline.pkg.InstalledFile", "trunkline.cfg.Sim", "trunkline.sim.Wifi",
                "trunkline.cfg.SiteTool", "trunkline.cfg.SiteEntry")) {
            for (var field : fields(cls).keySet()) {
                // pkg publish of one file needs a web server's folder and a certificate.
                if (cls.equals("trunkline.pkg.Record") && field.equals("published")) continue;
                if (!met.getOrDefault(cls, Set.of()).contains(field)) never.add(cls + "." + field);
            }
        }
        assertEquals(List.of(), never, "documented and never written");
    }

    @Test
    void everySettingsClassIsCovered() {
        var covered = Set.of("Webd", "Site", "Dnsd", "Ircd", "Certd", "CertSign", "Delegation", "Trunkline",
                "AutoRenew", "Eventd", "Sim", "SiteTool", "SiteEntry", "Maild", "Membersd", "Pbxd", "Printd", "Hostd",
                "Desk");
        var documented = classes.keySet().stream().filter(name -> name.startsWith("trunkline.cfg."))
                .map(name -> name.substring("trunkline.cfg.".length())).collect(java.util.stream.Collectors.toSet());
        assertEquals(new TreeSet<>(covered), new TreeSet<>(documented));
    }
}
