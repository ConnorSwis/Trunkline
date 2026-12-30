package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.graph.NodeKind;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The shipped {@code pbxd} with a hook which never returns: the computer's time limit ends it and pbxd goes on. */
class ExchangeHookTest {
    private int steps;

    private void run(NetworkWorld net, LuaNode node, String code) {
        var id = ++steps;
        node.computer().queueEvent("test_run", new Object[] { id, code });
        net.lua.runUntil(() -> node.value("result" + id) != null, Duration.ofSeconds(80));
        assertEquals("ok", node.value("result" + id), node.screen());
    }

    @Test
    void anEndlessLoopInTheHookDoesNotStopPbxd() throws IOException {
        try (var net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom())) {
            var router = NetworkWorld.at(0, 0, 0);
            net.device(router, NodeKind.ROUTER);
            net.cable(NetworkWorld.at(-1, 0, 0));
            net.cable(NetworkWorld.at(-2, 0, 0));
            var exchange = net.computer(1, NetworkWorld.at(-1, 0, 1));
            var client = net.computer(2, NetworkWorld.at(-2, 0, 1));
            var gateway = net.engine.router(router).ports().get(4).config().address().address().toString();
            var prefix = gateway.substring(0, gateway.lastIndexOf('.') + 1);
            var configure = "assert(trunkline.configure('eth0', {mode='static', address='%s/24', gateway='" + gateway
                    + "'}))\n";

            exchange.run(configure.formatted(prefix + "2") + """
                    local pbx = require('pbx.server')
                    local auth = require('trunkline.auth')
                    local config = assert(pbx.normalise({domain='acme.craft', expires=600,
                      accounts={alice=assert(auth.register('alice-pw', 1000))}, numbers={['200']={account='alice'}}}))
                    local h = fs.open('/etc/pbxd.cfg', 'w') h.write(textutils.serialise(config)) h.close()
                    fs.makeDir('/srv/pbxd')
                    h = fs.open('/srv/pbxd/hook.lua', 'w')
                    h.write('return { ask = function() while true do end end, used = function() while true do end end }')
                    h.close()
                    shell.run('pbxd')
                    harness.put('stopped', true)
                    """);
            client.run(configure.formatted(prefix + "3") + "EXCHANGE = '" + prefix + "2'\n"
                    + PureLuaTest.resource("support/textclient.lua"));
            exchange.computer().turnOn();
            client.computer().turnOn();
            net.lua.runUntil(() -> client.value("agent") != null, Duration.ofSeconds(30));

            // used() and ask() both loop: three such calls switch the hook off, and every request is answered.
            run(net, client, """
                    local reply = register('200', 'acme.craft', 'alice', 'alice-pw')
                    assert(reply.m == 'OK', reply.m)
                    for i = 1, 5 do
                      reply = rpc({ v = 1, m = 'INVITE', call = id(), seq = 1, from = '200@acme.craft',
                        to = '500@other.craft' }, 40)
                      assert(reply.m == 'REDIRECT', reply.m .. ' ' .. tostring(reply.code))
                    end
                    """);
            run(net, client, """
                    local reply = register('200', 'acme.craft', 'alice', 'alice-pw')
                    assert(reply.m == 'OK', reply.m)
                    """);
            assertEquals(null, exchange.value("stopped"), exchange.screen());
            net.lua.runUntil(() -> exchange.screen().contains("HOOK failing"), Duration.ofSeconds(10));
            var log = new String(Channels.newInputStream(exchange.disk().openForRead("srv/pbxd/pbxd.log")).readNBytes(4096),
                    StandardCharsets.UTF_8);
            assertTrue(log.contains("HOOK off until the file changes"), log);
        }
    }
}
