package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.service.AccessRules;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The computer's browser on a network which wants a service: one sentence, with the router's sign-up page. */
class PlanBrowserTest {
    private static final int WEST = 4;
    private static final int EAST = 5;

    @Test
    void theBrowserSaysThatServiceIsNeededAndWhereToSignUp() {
        try (var net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom())) {
            var router = NetworkWorld.at(0, 0, 0);
            net.device(router, NodeKind.ROUTER);
            for (var x = 1; x <= 4; x++) {
                net.cable(NetworkWorld.at(-x, 0, 0));
                net.cable(NetworkWorld.at(x, 0, 0));
            }
            var client = net.computer(1, NetworkWorld.at(-2, 0, 1));
            var web = net.computer(2, NetworkWorld.at(2, 0, 1));
            var ports = net.engine.router(router).ports();
            var east = ports.get(EAST).config().address().address().toString();
            var far = east.substring(0, east.lastIndexOf('.') + 1) + "2";
            web.run("assert(trunkline.configure('eth0', {mode='static', address='" + far + "/24', gateway='" + east
                    + "'}))\nwhile true do sleep(10) end");
            web.computer().turnOn();
            client.run("repeat sleep(0.5) until trunkline.interfaces().eth0.address\n"
                    + "harness.put('ready', true)\n"
                    + "repeat sleep(0.5) until trunkline.interfaces().eth0.restricted\n"
                    + "shell.run('browser', '" + far + "')");
            client.computer().turnOn();
            net.lua.runUntil(() -> client.value("ready") != null, Duration.ofSeconds(60));
            assertTrue(ports.get(WEST).config().address() != null);
            net.engine.router(router).setRules(new AccessRules(false, "https://net.craft/", List.of()));
            try {
                net.lua.runUntil(() -> flat(client).contains("https://net.craft/."), Duration.ofSeconds(60));
            } catch (AssertionError e) {
                System.out.println(client.screen());
                throw e;
            }
            assertTrue(flat(client).contains("This network needs a service before you can open this site: sign up"
                    + " at https://net.craft/."), client.screen());
            assertNull(client.failure());
        }
    }

    /** The screen as running text, however the browser wrapped it. */
    private static String flat(LuaNode node) {
        return node.screen().replaceAll("\\s+", " ");
    }
}
