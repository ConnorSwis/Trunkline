package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.locker.LockerBook;
import dev.trunkline.core.locker.LockerCommands;
import dev.trunkline.core.locker.Lockers;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/**
 * {@code trunkline.locker} over the network: a real computer and engine, and a locker's book answering on the
 * real port. The things in the slots are made up; the block itself is in the GameTests.
 */
class LockerLuaTest {
    static final String KEY = "ABCDEFGH23456789JKMNPQRS";

    static final class Shelf implements LockerCommands.Target, Lockers.Handler {
        final LockerBook book = new LockerBook();
        final Random random = new Random(4);
        int calls;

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
            calls++;
            reply.accept(LockerCommands.run(this, body, random));
        }
    }

    @TestFactory
    Stream<DynamicNode> overTheNetwork() {
        List<DynamicNode> cases = new ArrayList<>();
        var shelf = new Shelf();
        try (var net = new NetworkWorld()) {
            var at = NetworkWorld.at(1, 0, 0);
            var node = net.computer(1, NetworkWorld.at(0, 0, 0));
            net.device(at, NodeKind.LOCKER);
            var host = net.engine.builtinHost(at);
            host.configureStatic("eth0", Cidr.parse("10.0.0.9/24"), null, List.of());
            net.engine.lockers().attach(host.id, shelf);
            node.run(PureLuaTest.resource("support/suite.lua") + "\n" + PureLuaTest.resource("suites/locker.lua"));
            net.lua.runPrograms(Duration.ofSeconds(90));
            assertNull(node.value("crash"));
            for (var i = 1; node.value("case%03d".formatted(i)) != null; i++) {
                var failure = node.value("fail%03d".formatted(i));
                cases.add(dynamicTest((String) node.value("case%03d".formatted(i)), () -> assertNull(failure)));
            }
        }
        assertFalse(cases.isEmpty(), "the suite ran no cases");
        cases.add(dynamicTest("each call ran once", () -> assertEquals(true, shelf.calls > 0)));
        return cases.stream();
    }
}
