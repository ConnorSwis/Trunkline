package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.DynamicContainer.dynamicContainer;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dev.trunkline.luabridge.TrunklineLuaApi;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/** Runs the pure-Lua suites (parsers, layout, URLs, zones, storage) on a real CC computer. */
class PureLuaTest {
    static String resource(String name) {
        try (var stream = PureLuaTest.class.getResourceAsStream("/" + name)) {
            if (stream == null) throw new IllegalArgumentException("No resource " + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @TestFactory
    Stream<DynamicNode> suites() {
        return Stream.of("url", "server", "html", "dns", "storage", "syntax", "web", "image", "tools", "audit",
                "confirm", "examples", "sites", "bank_items", "review", "content", "tenants", "index",
                "packages", "shelf", "verify", "counter", "agree", "trade", "portal", "parts", "biz_approve", "pastebin").map(PureLuaTest::suite);
    }

    private static DynamicNode suite(String name) {
        List<DynamicNode> cases = new ArrayList<>();
        try (var world = new LuaWorld(LuaWorld.exampleRom())) {
            var node = world.computer(1).addApi(new TrunklineLuaApi())
                    .run(resource("support/suite.lua") + "\n" + resource("suites/" + name + ".lua"));
            world.runPrograms(Duration.ofSeconds(60));
            for (var i = 1; node.value("case%03d".formatted(i)) != null; i++) {
                var failure = node.value("fail%03d".formatted(i));
                cases.add(dynamicTest((String) node.value("case%03d".formatted(i)), () -> assertNull(failure)));
            }
        }
        assertFalse(cases.isEmpty(), "suite " + name + " ran no cases");
        return dynamicContainer(name, cases);
    }
}
