package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dan200.computercraft.api.filesystem.WritableMount;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.router.PortConfig;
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
 * Two LANs joined by a router, a registry node, a recursive resolver, a separate authoritative name server, a
 * web server and a client: all real computers running the shipped programs on the real engine.
 */
class NetworkTest {
    private static final int WEST = 4;
    private static final int EAST = 5;

    private static String lines(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    private static String read(WritableMount disk, String path) throws IOException {
        try (var channel = disk.openForRead(path)) {
            return new String(Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @TestFactory
    List<DynamicNode> twoNetworksJoinedByARouter() throws IOException {
        try (var net = new NetworkWorld()) {
            var router = NetworkWorld.at(0, 0, 0);
            net.device(router, NodeKind.ROUTER);
            for (var x = 1; x <= 4; x++) {
                net.cable(NetworkWorld.at(-x, 0, 0));
                net.cable(NetworkWorld.at(x, 0, 0));
            }
            net.device(NetworkWorld.at(-4, 0, 1), NodeKind.REGISTRY);
            var client = net.computer(1, NetworkWorld.at(-2, 0, 1));
            var resolver = net.computer(2, NetworkWorld.at(-3, 0, -1));
            var web = net.computer(3, NetworkWorld.at(2, 0, 1));
            var names = net.computer(4, NetworkWorld.at(3, 0, -1));

            var ports = net.engine.router(router).ports();
            var westGateway = ports.get(WEST).config().address().address().toString();
            var eastGateway = ports.get(EAST).config().address().address().toString();
            var west = westGateway.substring(0, westGateway.lastIndexOf('.') + 1);
            var east = eastGateway.substring(0, eastGateway.lastIndexOf('.') + 1);
            var resolverAddress = west + "2";
            var webAddress = east + "2";
            var namesAddress = east + "3";
            // The router's DHCP hands out our resolver on the client's LAN.
            var old = ports.get(WEST).config();
            net.engine.router(router).setPort(WEST, new PortConfig(old.address(), old.auto(), true, null, null,
                    List.of(dev.trunkline.core.addr.Ip4.parse(resolverAddress)), true));

            var constants = """
                    local GW_WEST, GW_EAST = "%s", "%s"
                    local RESOLVER, WEB, NAMES = "%s", "%s", "%s"
                    """.formatted(westGateway, eastGateway, resolverAddress, webAddress, namesAddress);

            resolver.run(constants + lines(
                    "assert(trunkline.configure('eth0', {mode='static', address=RESOLVER..'/24', gateway=GW_WEST}))",
                    "shell.run('dnsd', 'add', 'intranet.mc', '@', 'A', RESOLVER)",
                    "shell.run('dnsd')"));
            names.run(constants + lines(
                    "assert(trunkline.configure('eth0', {mode='static', address=NAMES..'/24', gateway=GW_EAST}))",
                    "local h = fs.open('/etc/dnsd.cfg', 'w')",
                    "h.write(textutils.serialise({recursive=false, zones={['corp.net']={",
                    "  {name='@', type='A', value=WEB}, {name='ns', type='A', value=NAMES},",
                    "  {name='shop', type='CNAME', value='@'}, {name='info', type='TXT', value='delegated zone'},",
                    "  {name='@', type='MX', value='shop', priority=5},",
                    "  {name='_irc._stream', type='SRV', value='shop', port=6667}}}}))",
                    "h.close()",
                    "shell.run('dnsd')"));
            for (var node : List.of(resolver, names)) node.computer().turnOn();
            until(net, () -> net.engine.host(2).listening(53) && net.engine.host(4).listening(53));

            web.run(constants + resource("support/webserver.lua"));
            web.computer().turnOn();
            until(net, () -> net.engine.host(3).listening(80));

            client.run(resource("support/suite.lua") + "\n" + constants + resource("suites/network.lua"));
            client.computer().turnOn();
            net.lua.runUntil(client::isDone, Duration.ofSeconds(180));

            var cases = new ArrayList<DynamicNode>();
            for (var i = 1; client.value("case%03d".formatted(i)) != null; i++) {
                var name = (String) client.value("case%03d".formatted(i));
                var failure = client.value("fail%03d".formatted(i));
                cases.add(dynamicTest(name, () -> assertNull(failure)));
            }
            assertFalse(cases.isEmpty(), "no cases ran");

            var accessLog = read(web.disk(), "srv/webd/access.log");
            cases.add(dynamicTest("the web server kept an access log", () -> {
                assertTrue(accessLog.contains("\"GET /"), accessLog);
                assertTrue(accessLog.contains("acme.craft"), accessLog);
            }));
            return cases;
        }
    }

    private static void until(NetworkWorld net, BooleanSupplier done) {
        net.lua.runUntil(done, Duration.ofSeconds(60));
    }

    private static String resource(String name) {
        return PureLuaTest.resource(name);
    }
}
