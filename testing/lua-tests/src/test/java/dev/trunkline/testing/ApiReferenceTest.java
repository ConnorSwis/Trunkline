package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.locker.LockerBook;
import dev.trunkline.core.locker.LockerCommands;
import dev.trunkline.core.locker.Lockers;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.luabridge.TrunklineLuaApi;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * The API reference (docs/api, generated to api.json) against the code: names and parameter counts both ways,
 * example values against their classes, and every example run on a real computer.
 */
class ApiReferenceTest {
    private static final Path API = LuaWorld.modRom().resolve("../../../../../../../../docs/api").normalize();
    private static final String KEY = "ABCDEFGH23456789JKMNPQRS";

    private static String json() throws IOException {
        return Files.readString(API.resolve("generated/api.json"));
    }

    /** The definitions of the modules of examples/ (docs/api/examples). */
    private static String examplesJson() throws IOException {
        return Files.readString(API.resolve("generated/examples.json"));
    }

    @Test
    void namesParametersAndExampleValuesMatch() throws IOException {
        var program = "local API_JSON = [==========[" + json() + "]==========]\n"
                + "local EXAMPLES_JSON = [==========[" + examplesJson() + "]==========]\n"
                + PureLuaTest.resource("support/apicheck.lua");
        try (var world = new LuaWorld(LuaWorld.exampleRom())) {
            var node = world.computer(1).addApi(new TrunklineLuaApi()).run(program);
            world.runPrograms(Duration.ofSeconds(60));
            assertNull(node.failure());
            var faults = new ArrayList<String>();
            for (var i = 1; node.value("fault%03d".formatted(i)) != null; i++) {
                faults.add((String) node.value("fault%03d".formatted(i)));
            }
            assertEquals("", String.join("\n", faults));
            assertFalse(((Number) node.value("checked")).intValue() == 0, "no module was checked");
        }
    }

    @Test
    void aProviderCallWithAWrongArgumentSaysSo() {
        try (var world = new LuaWorld()) {
            var node = world.computer(1).run("""
                    local provider = require("trunkline.provider")
                    local a, code, message = provider.releasePrefix("acme")
                    harness.put("release", tostring(a) .. " " .. tostring(code) .. " " .. tostring(message))
                    local b, other = provider.requestPrefix("acme", {})
                    harness.put("request", tostring(b) .. " " .. tostring(other))""");
            world.runPrograms(Duration.ofSeconds(30));
            assertNull(node.failure());
            assertEquals("nil invalid give the prefix to release, such as 20.0.0.0/27", node.value("release"));
            assertEquals("nil invalid", node.value("request"));
        }
    }

    private record Example(String name, String code, boolean serves, JsonObject event) {
    }

    private static List<Example> examples() throws IOException {
        var out = new ArrayList<Example>();
        var entries = JsonParser.parseString(json()).getAsJsonObject().getAsJsonArray("entries");
        entries.addAll(JsonParser.parseString(examplesJson()).getAsJsonObject().getAsJsonArray("entries"));
        for (var entry : entries) {
            for (var cls : entry.getAsJsonObject().getAsJsonArray("classes")) {
                var one = cls.getAsJsonObject();
                var name = one.get("name").getAsString();
                add(out, name, one, name.startsWith("event.") && !one.get("example").getAsString().isEmpty() ? one : null);
                for (var function : one.getAsJsonArray("functions")) {
                    var f = function.getAsJsonObject();
                    add(out, name + " " + f.get("name").getAsString(), f, null);
                }
            }
        }
        return out;
    }

    private static void add(List<Example> out, String name, JsonObject owner, JsonObject event) {
        var at = 0;
        for (JsonElement element : owner.getAsJsonArray("examples")) {
            var example = element.getAsJsonObject();
            var mode = example.get("mode").getAsString();
            at++;
            if (mode.equals("norun")) continue;
            out.add(new Example(name + " #" + at, example.get("code").getAsString(), mode.equals("serves"), event));
        }
    }

    @TestFactory
    List<DynamicNode> everyExampleRuns() throws IOException {
        var cases = new ArrayList<DynamicNode>();
        for (var example : examples()) cases.add(dynamicTest(example.name(), () -> run(example)));
        assertFalse(cases.isEmpty(), "no examples");
        return cases;
    }

    /** The locker of the stage: the mod's own slot logic, with three apples in slot 1. */
    private static final class Shelf implements LockerCommands.Target, Lockers.Handler {
        private final LockerBook book = new LockerBook();
        private final Random random = new Random(4);

        @Override
        public LockerBook book() {
            return book;
        }

        @Override
        public List<Map<String, Object>> items(int slot) {
            return slot == 0 ? List.of(Map.of("name", "minecraft:apple", "count", 3)) : List.of();
        }

        @Override
        public void changed() {
        }

        @Override
        public String key() {
            return KEY;
        }

        @Override
        public void call(String body, Consumer<String> reply) {
            reply.accept(LockerCommands.run(this, body, random));
        }
    }

    /**
     * The stage every example stands on: the computer itself (10.0.0.1), a neighbour "peer.mc" (10.0.0.2) with a
     * name server, a line echo on port 7 and a datagram echo on port 5000, a mail server for ada@peer.mc and
     * bob@peer.mc (password "hunter22"), a phone exchange which gives out numbers and a print server without a
     * printer, and a locker. {@code peripheral.find}
     * gives a pretend locker which answers with the locker's own logic over the network.
     */
    private static void run(Example example) {
        try (var net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom())) {
            for (var x = 1; x <= 4; x++) net.cable(NetworkWorld.at(x, 0, 0));
            var locker = NetworkWorld.at(5, 0, 0);
            var client = net.computer(1, NetworkWorld.at(1, 0, 1));
            var peer = net.computer(2, NetworkWorld.at(3, 0, 1));
            net.device(locker, NodeKind.LOCKER);
            var host = net.engine.builtinHost(locker);
            host.configureStatic("eth0", Cidr.parse("10.0.0.9/24"), null, List.of());
            net.engine.lockers().attach(host.id, new Shelf());
            peer.run("""
                    assert(trunkline.configure("eth0", { mode = "static", address = "10.0.0.2/24" }))
                    shell.run("dnsd", "add", "peer.mc", "@", "A", "10.0.0.2")
                    shell.run("dnsd", "add", "peer.mc", "@", "MX", "10", "@")
                    local net = require("trunkline.net")
                    local scheduler = net.scheduler()
                    assert(net.serve(7, function(conn)
                      while true do
                        local line = conn:readLine(10)
                        if not line then return end
                        conn:send(line .. "\\n")
                      end
                    end, { scheduler = scheduler }))
                    scheduler:spawn(function()
                      local socket = assert(net.udp(5000))
                      while true do
                        local address, port, data = socket:receive()
                        socket:send(address, port, data)
                      end
                    end)
                    local mailserver = require("mailer.server")
                    local mailing = mailserver.defaults()
                    mailing.domains = { "peer.mc" }
                    assert(mailserver.addUser(mailing, "ada@peer.mc", "hunter22"))
                    assert(mailserver.addUser(mailing, "bob@peer.mc", "hunter22"))
                    assert(mailserver.start({ scheduler = scheduler, config = function() return mailing end }))
                    local printserver = require("printing.server")
                    local printing = assert(printserver.new({ name = "Hall" },
                      { data = "/print", printers = function() return {} end }))
                    assert(printserver.serve(printing, { scheduler = scheduler }))
                    local line = assert(net.udp(5060))
                    local exchange = assert(require("pbx.server").new(
                      { domain = "peer.mc", signup = { enabled = true } },
                      { data = "/pbx", send = function(address, port, text) line:send(address, port, text) end }))
                    scheduler:spawn(function()
                      while true do
                        local address, port, data = line:receive(0.5)
                        if address then exchange:datagram(address, port, data) end
                        exchange:tick()
                      end
                    end)
                    parallel.waitForAny(function() shell.run("dnsd") end, function() scheduler:run() end)""");
            peer.computer().turnOn();
            net.lua.runUntil(() -> net.engine.host(2).listening(53) && net.engine.host(2).listening(7)
                    && net.engine.host(2).listening(5000) && net.engine.host(2).listening(25)
                    && net.engine.host(2).listening(631) && net.engine.host(2).listening(5060), Duration.ofSeconds(30));
            client.run(client(example));
            client.computer().turnOn();
            if (example.serves()) {
                var until = System.nanoTime() + Duration.ofSeconds(3).toNanos();
                net.lua.runUntil(() -> System.nanoTime() > until, Duration.ofSeconds(10));
                assertFalse(client.isDone(), "the server stopped:\n" + client.screen());
            } else {
                net.lua.runUntil(client::isDone, Duration.ofSeconds(30));
            }
            System.out.println("example " + example.name() + " printed:\n" + client.screen().stripTrailing());
        }
    }

    private static String client(Example example) {
        var stage = """
                assert(trunkline.configure("eth0", { mode = "static", address = "10.0.0.1/24", dns = { "10.0.0.2" } }))
                local remote = assert(require("trunkline.locker").connect("10.0.0.9", "%s"))
                local pretend = setmetatable({
                  find = function(kind)
                    if kind ~= "trunkline_locker" then return nil end
                    local device = {}
                    for _, name in ipairs({ "slots", "setCode", "clearCode", "keepCode", "find" }) do
                      device[name] = remote[name]
                    end
                    return device
                  end,
                }, { __index = peripheral })
                local env = setmetatable({ peripheral = pretend, require = require }, { __index = _ENV })
                local example = assert(load([==[
                %s
                ]==], "=example", "t", env))
                """.formatted(KEY, example.code());
        if (example.event() == null) return stage + "example()";
        // The event of the class's Example, its values in the order of the fields.
        var values = new LinkedHashMap<String, Integer>();
        var names = new StringBuilder();
        for (var field : example.event().getAsJsonArray("fields")) {
            values.put(field.getAsJsonObject().get("name").getAsString(), values.size() + 1);
        }
        values.keySet().forEach(name -> names.append('"').append(name).append("\", "));
        return stage + """
                local values, names = %s, { %s}
                parallel.waitForAll(example, function()
                  sleep(0.2)
                  local args = {}
                  for i, name in ipairs(names) do args[i] = values[name] end
                  os.queueEvent("%s", table.unpack(args, 1, #names))
                end)""".formatted(example.event().get("example").getAsString(), names,
                example.event().get("name").getAsString().substring("event.".length()));
    }
}
