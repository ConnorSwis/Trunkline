package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.luabridge.TrunklineLuaApi;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * The programs of the wiki's guides, taken from the pages as printed. A block to run is written
 * {@code <!-- file: tag path -->}; the tag names the computer it goes to in one of the cases below.
 */
class WikiGuideTest {
    private static final Path GUIDES =
            LuaWorld.modRom().resolve("../../../../../../../../wiki/guides").normalize();

    private static Map<String, String> files(String tag) throws IOException {
        var block = Pattern.compile("(?ms)^<!-- file: (\\S+) (\\S+) -->\\n```\\w*\\n(.*?)^```$");
        Map<String, String> found = new LinkedHashMap<>();
        try (var pages = Files.list(GUIDES)) {
            for (var page : pages.sorted().toList()) {
                var match = block.matcher(Files.readString(page));
                while (match.find()) {
                    if (match.group(1).equals(tag)) found.put(match.group(2), match.group(3));
                }
            }
        }
        assertFalse(found.isEmpty(), "no files tagged " + tag);
        return found;
    }

    private static void put(LuaNode node, Map<String, String> files) throws IOException {
        for (var file : files.entrySet()) {
            var path = file.getKey().substring(1);
            var slash = path.lastIndexOf('/');
            if (slash > 0) node.disk().makeDirectory(path.substring(0, slash));
            LuaWorld.write(node.disk(), path, file.getValue());
        }
    }

    /** A home router with a registry, a server and a visitor, as the guides describe; the case runs both. */
    private static List<DynamicNode> run(String name, Map<String, String> server, Map<String, String> visitor)
            throws IOException {
        try (var net = new NetworkWorld(new NetLimits(), LuaWorld.exampleRom())) {
            net.engine.put(NodeSpec.device(NetworkWorld.at(0, 0, 0), NodeKind.ROUTER, Map.of("role", "home")));
            net.cable(NetworkWorld.at(-1, 0, 0));
            net.cable(NetworkWorld.at(1, 0, 0));
            net.cable(NetworkWorld.at(0, 0, -1));
            net.device(NetworkWorld.at(0, 0, -2), NodeKind.REGISTRY);
            var one = net.computer(1, NetworkWorld.at(-2, 0, 0));
            var two = net.computer(2, NetworkWorld.at(2, 0, 0));
            put(one, server);
            put(two, visitor);
            var drive = PureLuaTest.resource("support/drive.lua") + "\n" + PureLuaTest.resource("support/suite.lua")
                    + "\n";
            one.run(drive + "local CASE = '" + name + "'\n" + PureLuaTest.resource("support/wiki/server.lua"));
            two.run(drive + "local CASE = '" + name + "'\n" + PureLuaTest.resource("support/wiki/visitor.lua"));
            one.computer().turnOn();
            two.computer().turnOn();
            net.lua.runUntil(() -> two.isDone() || one.failure() != null, Duration.ofSeconds(200));
            assertNull(one.failure(), "server");
            assertNull(two.failure(), "visitor");
            var cases = new ArrayList<DynamicNode>();
            for (var i = 1; two.value("case%03d".formatted(i)) != null; i++) {
                var failure = two.value("fail%03d".formatted(i));
                cases.add(dynamicTest(name + ": " + two.value("case%03d".formatted(i)), () -> assertNull(failure)));
            }
            assertFalse(cases.isEmpty(), "no cases ran");
            return cases;
        }
    }

    @TestFactory
    List<DynamicNode> websites() throws IOException {
        return run("web", files("web"), Map.of());
    }

    @TestFactory
    List<DynamicNode> phoneApp() throws IOException {
        return run("app", files("app"), Map.of());
    }

    /** The notice site of the phone apps page, on the web server settings printed above it. */
    @TestFactory
    List<DynamicNode> notices() throws IOException {
        var server = new LinkedHashMap<>(files("notices"));
        server.put("/etc/webd.cfg", files("app").get("/etc/webd.cfg"));
        return run("notices", server, Map.of());
    }

    @TestFactory
    List<DynamicNode> stockService() throws IOException {
        return run("stock", files("stock"), files("stockclient"));
    }

    @TestFactory
    List<DynamicNode> firstProgram() throws IOException {
        return run("greeter", files("greeter"), files("greeterclient"));
    }

    @TestFactory
    List<DynamicNode> siteAccounts() throws IOException {
        return run("members", files("members"), Map.of());
    }

    @TestFactory
    List<DynamicNode> ticketDoor() throws IOException {
        return run("doors", Map.of(), files("doors"));
    }

    @TestFactory
    List<DynamicNode> lockerLoading() throws IOException {
        return run("load", Map.of(), files("load"));
    }

    @TestFactory
    List<DynamicNode> saleOnce() throws IOException {
        return run("sale", Map.of(), files("sale"));
    }

    /** Every Lua block of the wiki compiles. */
    @Test
    void luaBlocksParse() throws IOException {
        var program = new StringBuilder();
        var count = 0;
        var block = Pattern.compile("(?ms)^([ ]*)```lua\\n(.*?)^\\1```");
        try (var pages = Files.walk(GUIDES.getParent())) {
            for (var page : pages.filter(p -> p.toString().endsWith(".md")).sorted().toList()) {
                var match = block.matcher(Files.readString(page));
                while (match.find()) {
                    // A settings file is a table alone, which Lua compiles only after "return".
                    program.append("do local code = [====[\n")
                            .append(match.group(2).replaceAll("(?m)^" + match.group(1), ""))
                            .append("]====] local ok, err = load(code) ok = ok or load('return ' .. code) ")
                            .append("harness.put('s").append(++count).append("', ok and 'ok' or '")
                            .append(page.getFileName()).append(": ' .. err) end\n");
                }
            }
        }
        assertFalse(count == 0, "no samples found");
        try (var world = new LuaWorld()) {
            var node = world.computer(1).addApi(new TrunklineLuaApi()).run(program.toString());
            world.runPrograms(Duration.ofSeconds(60));
            assertNull(node.failure());
            for (var i = 1; i <= count; i++) assertEquals("ok", node.value("s" + i));
        }
    }
}
