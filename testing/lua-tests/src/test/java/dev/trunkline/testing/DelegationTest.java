package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.core.service.CustomerBook;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A name delegated to its owner's name server, on a network behind a second router: asked through the registry
 * (which only refers), and through a recursive name server on the customer's side behind a router with plans.
 */
class DelegationTest {
    private static final int WEST = 4;
    private static final int EAST = 5;

    private static String lines(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    private static String log(LuaNode node) {
        try (var channel = node.disk().openForRead("srv/dnsd/dnsd.log")) {
            return new String(Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    @Test
    void aDelegatedNameIsFoundThroughTheRegistryAndAResolverWithoutAPlanSaysWhyItCannot() {
        try (var net = new NetworkWorld()) {
            var near = NetworkWorld.at(0, 0, 0);
            var far = NetworkWorld.at(10, 0, 0);
            net.device(near, NodeKind.ROUTER);
            net.device(far, NodeKind.ROUTER);
            for (var x = 1; x <= 9; x++) net.cable(NetworkWorld.at(x, 0, 0));
            for (var x = 1; x <= 4; x++) {
                net.cable(NetworkWorld.at(-x, 0, 0));
                net.cable(NetworkWorld.at(10 + x, 0, 0));
            }
            net.device(NetworkWorld.at(-4, 0, 1), NodeKind.REGISTRY);
            var client = net.computer(1, NetworkWorld.at(-2, 0, 1));
            var resolver = net.computer(2, NetworkWorld.at(-3, 0, -1));
            var names = net.computer(3, NetworkWorld.at(12, 0, 1));

            var nearPorts = net.engine.router(near).ports();
            var gateway = nearPorts.get(WEST).config().address().address().toString();
            var resolverAddress = gateway.substring(0, gateway.lastIndexOf('.') + 1) + "2";
            var farGateway = net.engine.router(far).ports().get(EAST).config().address().address().toString();
            var namesAddress = farGateway.substring(0, farGateway.lastIndexOf('.') + 1) + "2";

            resolver.run(lines(
                    "assert(trunkline.configure('eth0', {mode='static', address='" + resolverAddress
                            + "/24', gateway='" + gateway + "'}))",
                    "shell.run('dnsd')"));
            names.run(lines(
                    "local NAMES = '" + namesAddress + "'",
                    "assert(trunkline.configure('eth0', {mode='static', address=NAMES..'/24', gateway='" + farGateway
                            + "'}))",
                    "local registry = require('trunkline.registry')",
                    "local ok, code, message",
                    "repeat sleep(1) ok, code, message = registry.register('site.craft') until ok",
                    "assert(registry.setNs('site.craft', {{host='ns.site.craft', a=NAMES}}))",
                    "local h = fs.open('/etc/dnsd.cfg', 'w')",
                    "h.write(textutils.serialise({recursive=false, zones={['site.craft']={",
                    "  {name='@', type='A', value=NAMES}, {name='*', type='A', value=NAMES}}}}))",
                    "h.close()",
                    "harness.put('ready', true)",
                    "shell.run('dnsd')"));
            client.run(lines(
                    "local dns = require('trunkline.dns')",
                    "repeat sleep(0.5) until trunkline.interfaces().eth0.address",
                    "local i = 0",
                    "while true do",
                    "  i = i + 1",
                    // A new name every time: nothing is answered from a cache.
                    "  local name = 'h'..i..'.site.craft'",
                    "  local a, code = dns.resolveHost(name, {timeout=3})",
                    "  harness.put('direct', a or code)",
                    "  local b, code2 = dns.resolveHost(name, {server='" + resolverAddress + "', noCache=true})",
                    "  harness.put('via', b or code2)",
                    "  harness.put('round', i)",
                    "  sleep(1)",
                    "end"));
            names.computer().turnOn();
            resolver.computer().turnOn();
            net.lua.runUntil(() -> names.value("ready") != null, Duration.ofSeconds(60));
            client.computer().turnOn();
            try {
                net.lua.runUntil(() -> namesAddress.equals(client.value("direct"))
                        && namesAddress.equals(client.value("via")), Duration.ofSeconds(90));

                // The client's router wants a service. The client has one; the name server beside it has none.
                var router = net.engine.router(near);
                router.setRules(new AccessRules(false, "https://net.craft/", List.of()));
                var customer = router.deviceAt(net.engine.host(1).interfaces().getFirst().address().address());
                router.change(customer, new CustomerBook.Change().name("Day").bytes(-1));
                net.lua.runUntil(() -> !namesAddress.equals(client.value("via"))
                        && log(resolver).contains("has no service on its router"), Duration.ofSeconds(90));
                var round = ((Number) client.value("round")).intValue();
                net.lua.runUntil(() -> ((Number) client.value("round")).intValue() > round + 1,
                        Duration.ofSeconds(60));
                assertTrue(namesAddress.equals(client.value("direct")), "the customer's own lookup: "
                        + client.value("direct"));

                router.change(router.deviceAt(dev.trunkline.core.addr.Ip4.parse(resolverAddress)),
                        new CustomerBook.Change().name("Server").bytes(-1));
                net.lua.runUntil(() -> namesAddress.equals(client.value("via")), Duration.ofSeconds(90));
            } catch (AssertionError e) {
                System.out.println("client " + client.values() + " " + client.screen());
                System.out.println("resolver " + log(resolver));
                System.out.println("names " + names.screen() + " " + names.failure());
                throw e;
            }
        }
    }
}
