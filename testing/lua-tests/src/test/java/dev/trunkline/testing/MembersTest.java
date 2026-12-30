package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dev.trunkline.core.graph.NodeKind;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/**
 * One account for a domain, between four real computers: membersd beside webd, the mail, chat, phone, print and a
 * second web site on another computer, membersd alone for another domain, and a visitor.
 */
class MembersTest {
    private static String resource(String name) {
        return PureLuaTest.resource(name);
    }

    @TestFactory
    List<DynamicNode> oneAccountForADomain() {
        try (var net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom())) {
            var router = NetworkWorld.at(0, 0, 0);
            net.device(router, NodeKind.ROUTER);
            for (var x = 1; x <= 5; x++) net.cable(NetworkWorld.at(x, 0, 0));
            net.device(NetworkWorld.at(5, 0, 1), NodeKind.REGISTRY);
            var names = new String[] { "client", "keeper", "services", "solo" };
            var nodes = new LuaNode[names.length];
            for (var i = 0; i < names.length; i++) {
                nodes[i] = net.computer(i + 1, NetworkWorld.at(i + 1, 0, -1));
                var program = resource("support/drive.lua") + "\n";
                if (i == 0) program += resource("support/suite.lua") + "\n";
                nodes[i].run(program + resource("support/members/" + names[i] + ".lua"));
            }
            for (var node : nodes) node.computer().turnOn();
            var client = nodes[0];
            net.lua.runUntil(() -> client.isDone() || failed(nodes), Duration.ofSeconds(480));
            for (var i = 0; i < nodes.length; i++) assertNull(nodes[i].failure(), names[i]);

            var cases = new ArrayList<DynamicNode>();
            for (var i = 1; client.value("case%03d".formatted(i)) != null; i++) {
                var failure = client.value("fail%03d".formatted(i));
                cases.add(dynamicTest((String) client.value("case%03d".formatted(i)), () -> assertNull(failure)));
            }
            assertFalse(cases.isEmpty(), "no cases ran");
            return cases;
        }
    }

    private static boolean failed(LuaNode[] nodes) {
        for (var node : nodes) {
            if (node.failure() != null) return true;
        }
        return false;
    }
}
