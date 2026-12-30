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
 * The business programs on real computers: two banks, a shop, a provider, the owner's desk with the members, and a
 * visitor who is also the phone which approves payments. Chests and the router are pretend peripherals.
 */
class BusinessTest {
    private static String resource(String name) {
        return PureLuaTest.resource(name);
    }

    @TestFactory
    List<DynamicNode> bankShopProviderAndDesk() {
        return world(new String[] { "client", "bank", "other", "shop", "isp", "desk" });
    }

    /** Web space, a site with a shop, packages and a search engine, with the same bank. */
    @TestFactory
    List<DynamicNode> sitesSharingAndPrinting() {
        return world(new String[] { "sharing", "bank", "host", "pub", "find" });
    }

    private static List<DynamicNode> world(String[] names) {
        try (var net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom())) {
            var router = NetworkWorld.at(0, 0, 0);
            net.device(router, NodeKind.ROUTER);
            for (var x = 1; x <= 6; x++) net.cable(NetworkWorld.at(x, 0, 0));
            net.device(NetworkWorld.at(6, 0, 1), NodeKind.REGISTRY);
            var nodes = new LuaNode[names.length];
            for (var i = 0; i < names.length; i++) {
                nodes[i] = net.computer(i + 1, NetworkWorld.at(i + 1, 0, -1));
                var program = resource("support/drive.lua") + "\n";
                program += i == 0 ? resource("support/suite.lua") + "\n" + resource("support/business/visitor.lua") + "\n" : resource("support/business/common.lua") + "\n";
                nodes[i].run(program + resource("support/business/" + names[i] + ".lua"));
            }
            for (var node : nodes) node.computer().turnOn();
            var client = nodes[0];
            try {
                net.lua.runUntil(() -> client.isDone() || failed(nodes), Duration.ofSeconds(900));
            } catch (AssertionError e) {
                for (var i = 0; i < nodes.length; i++) System.out.println("== " + names[i] + "\n" + nodes[i].screen());
                for (var i = 1; client.value("case%03d".formatted(i)) != null; i++) {
                    System.out.println(client.value("case%03d".formatted(i)) + " " + client.value("fail%03d".formatted(i)));
                }
                throw e;
            }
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
