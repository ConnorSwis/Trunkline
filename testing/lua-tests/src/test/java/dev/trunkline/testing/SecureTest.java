package dev.trunkline.testing;

import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.NodeKind;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Secure streams and signed statements between real computers, over the real engine and registry. */
class SecureTest {
    private static String script(String name) {
        return PureLuaTest.resource("support/" + name + ".lua");
    }

    private static void run(NetworkWorld net, LuaNode... nodes) {
        net.lua.runUntil(() -> nodes[0].isDone(), Duration.ofSeconds(120));
    }

    private static LuaNode[] world(NetworkWorld net, String... scripts) {
        var router = NetworkWorld.at(0, 0, 0);
        net.device(router, NodeKind.ROUTER);
        for (var x = 1; x <= 4; x++) net.cable(NetworkWorld.at(x, 0, 0));
        net.device(NetworkWorld.at(4, 0, 1), NodeKind.REGISTRY);
        var nodes = new LuaNode[scripts.length];
        for (int i = 0; i < scripts.length; i++) {
            nodes[i] = net.computer(i + 1, NetworkWorld.at(i + 1, 0, -1));
            nodes[i].run(script(scripts[i]));
        }
        for (var node : nodes) node.computer().turnOn();
        return nodes;
    }

    @Test
    void handshakesTransfersAndRefusals() {
        try (var net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom())) {
            var nodes = world(net, "secure_client", "secure_server", "secure_middle");
            run(net, nodes);
        }
    }

    @Test
    void limits() {
        var limits = new NetLimits();
        limits.maxSecurePerHost = 3;
        limits.maxSecure = 5;
        limits.secureHandshakeTicks = 60;
        try (var net = new NetworkWorld(limits, LuaWorld.exampleRom())) {
            var nodes = world(net, "secure_limits", "secure_silent");
            run(net, nodes);
        }
    }
}
