package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicContainer.dynamicContainer;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dan200.computercraft.api.filesystem.WritableMount;
import dev.trunkline.core.graph.NodeKind;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/**
 * Mail between two independently run domains on real computers: a.craft (and a2.craft) with records hosted by
 * the registry, b.craft delegated to its own name server, on two LANs joined by a router. The test restarts
 * the servers when the client asks it to.
 */
class MailTest {
    private static final int WEST = 4;
    private static final int EAST = 5;
    private static final int SERVER_A = 2;
    private static final int SERVER_B = 3;

    private static String resource(String name) {
        return PureLuaTest.resource(name);
    }

    private static String suite(String constants, String name) {
        return resource("support/suite.lua") + "\n" + resource("support/mail.lua") + "\n" + constants
                + resource("suites/" + name + ".lua");
    }

    private static List<DynamicNode> cases(LuaNode node) {
        var out = new ArrayList<DynamicNode>();
        for (var i = 1; node.value("case%03d".formatted(i)) != null; i++) {
            var name = (String) node.value("case%03d".formatted(i));
            var failure = node.value("fail%03d".formatted(i));
            out.add(dynamicTest(name, () -> assertNull(failure)));
        }
        assertFalse(out.isEmpty(), "no cases ran on computer " + node.computer().getID());
        return out;
    }

    private static String read(WritableMount disk, String path) throws IOException {
        try (var channel = disk.openForRead(path)) {
            return new String(Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static List<String> list(WritableMount disk, String path) throws IOException {
        var out = new ArrayList<String>();
        if (disk.exists(path)) disk.list(path, out);
        return out;
    }

    private static int count(WritableMount disk, String folder, String text) throws IOException {
        var found = 0;
        for (var name : list(disk, folder)) {
            var contents = read(disk, folder + "/" + name);
            if (contents.substring(0, contents.indexOf('\n')).contains(text)) found++;
        }
        return found;
    }

    private static void until(NetworkWorld net, BooleanSupplier done) {
        net.lua.runUntil(done, Duration.ofSeconds(60));
    }

    @TestFactory
    List<DynamicNode> twoMailDomains() throws IOException {
        try (var net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom())) {
            var router = NetworkWorld.at(0, 0, 0);
            net.device(router, NodeKind.ROUTER);
            for (var x = 1; x <= 5; x++) {
                net.cable(NetworkWorld.at(-x, 0, 0));
                net.cable(NetworkWorld.at(x, 0, 0));
            }
            net.device(NetworkWorld.at(-5, 0, 1), NodeKind.REGISTRY);
            var resolver = net.computer(1, NetworkWorld.at(-2, 0, 1));
            var serverA = net.computer(SERVER_A, NetworkWorld.at(-3, 0, -1));
            var serverB = net.computer(SERVER_B, NetworkWorld.at(2, 0, 1));
            var names = net.computer(4, NetworkWorld.at(3, 0, -1));
            var client = net.computer(5, NetworkWorld.at(-4, 0, -1));
            var attacker = net.computer(6, NetworkWorld.at(4, 0, 1));

            var ports = net.engine.router(router).ports();
            var westGateway = ports.get(WEST).config().address().address().toString();
            var eastGateway = ports.get(EAST).config().address().address().toString();
            var west = westGateway.substring(0, westGateway.lastIndexOf('.') + 1);
            var east = eastGateway.substring(0, eastGateway.lastIndexOf('.') + 1);
            var constants = """
                    local GW_WEST, GW_EAST = "%s", "%s"
                    local RESOLVER, MAIL_A, CLIENT = "%s", "%s", "%s"
                    local MAIL_B, NAMES_B, ATTACKER, NOBODY = "%s", "%s", "%s", "%s"
                    local function online(address, gateway)
                      assert(trunkline.configure("eth0", { mode = "static", address = address .. "/24",
                        gateway = gateway, dns = { RESOLVER } }))
                    end
                    """.formatted(westGateway, eastGateway, west + "2", west + "3", west + "4",
                    east + "2", east + "3", east + "4", east + "200");

            resolver.run(constants + "online(RESOLVER, GW_WEST)\nshell.run('dnsd')\n");
            resolver.computer().turnOn();
            until(net, () -> net.engine.host(1).listening(53));
            names.run(constants + resource("support/mail_names_b.lua"));
            names.computer().turnOn();
            until(net, () -> net.engine.host(4).listening(53));
            serverA.run(constants + resource("support/mail_server_a.lua"));
            serverA.computer().turnOn();
            until(net, () -> net.engine.host(SERVER_A).listening(25));
            serverB.run(constants + resource("support/mail_server_b.lua"));
            serverB.computer().turnOn();
            until(net, () -> net.engine.host(SERVER_B).listening(25));

            var nodes = new ArrayList<DynamicNode>();

            client.run(suite(constants, "mail_client"));
            client.computer().turnOn();
            var handled = new ArrayList<String>();
            while (true) {
                net.lua.runUntil(() -> client.isDone()
                        || (client.value("step") != null && !handled.contains((String) client.value("step"))),
                        Duration.ofSeconds(240));
                if (client.isDone()) break;
                var step = (String) client.value("step");
                handled.add(step);
                switch (step) {
                    case "stop-b" -> {
                        serverB.computer().shutdown();
                        until(net, () -> !serverB.computer().isOn() && !net.engine.host(SERVER_B).listening(25));
                    }
                    case "restart-a" -> {
                        var queued = list(serverA.disk(), "srv/maild/queue");
                        assertEquals(1, queued.size(), "the message for the stopped server is queued: " + queued);
                        serverA.computer().shutdown();
                        until(net, () -> !serverA.computer().isOn() && !net.engine.host(SERVER_A).listening(25));
                        serverA.computer().turnOn();
                        until(net, () -> net.engine.host(SERVER_A).listening(25));
                    }
                    case "start-b" -> {
                        serverB.computer().turnOn();
                        until(net, () -> net.engine.host(SERVER_B).listening(25));
                    }
                    case "restart-b" -> {
                        serverB.computer().shutdown();
                        until(net, () -> !serverB.computer().isOn() && !net.engine.host(SERVER_B).listening(25));
                        // Leave one message as an interrupted replace would: only its backup.
                        var inbox = "srv/maild/users/b.craft/bob/inbox";
                        var victim = list(serverB.disk(), inbox).get(0);
                        serverB.disk().rename(inbox + "/" + victim, inbox + "/." + victim + ".bak");
                        serverB.computer().turnOn();
                        until(net, () -> net.engine.host(SERVER_B).listening(25));
                    }
                    default -> throw new AssertionError("unknown step " + step);
                }
                client.computer().queueEvent("harness_go", new Object[] { step });
            }
            nodes.add(dynamicContainer("client", cases(client)));

            attacker.run(suite(constants, "mail_attacker"));
            attacker.computer().turnOn();
            net.lua.runUntil(attacker::isDone, Duration.ofSeconds(120));
            nodes.add(dynamicContainer("hostile input", cases(attacker)));

            var queue = list(serverA.disk(), "srv/maild/queue");
            var logB = read(serverB.disk(), "srv/maild/maild.log")
                    + (serverB.disk().exists("srv/maild/maild.log.1") ? read(serverB.disk(), "srv/maild/maild.log.1") : "");
            var held = count(serverB.disk(), "srv/maild/users/b.craft/bob/inbox", "While you were down");
            nodes.add(dynamicTest("the outbound queue drained", () -> assertEquals(List.of(), queue)));
            nodes.add(dynamicTest("the deferred message was stored exactly once", () -> assertEquals(1, held)));
            nodes.add(dynamicTest("refused forgeries are logged", () -> assertTrue(
                    logB.contains("claiming our domain") || logB.contains("not a mail server"), logB)));
            return nodes;
        }
    }

    @TestFactory
    List<DynamicNode> administration() {
        try (var net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom())) {
            net.cable(NetworkWorld.at(1, 0, 0));
            var node = net.computer(1, NetworkWorld.at(1, 0, 1));
            node.run(suite("", "mail_admin"));
            node.computer().turnOn();
            net.lua.runUntil(node::isDone, Duration.ofSeconds(120));
            return cases(node);
        }
    }
}
