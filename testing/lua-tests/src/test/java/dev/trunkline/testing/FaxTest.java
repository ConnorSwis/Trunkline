package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.fax.FaxInbox;
import dev.trunkline.core.fax.FaxResult;
import dev.trunkline.core.fax.ReceivedFax;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.phone.PhoneConfig;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;

/**
 * The fax machine's core service against the shipped {@code pbxd}: two exchanges with certificates, two
 * telephones run by the mod, a signed introduction and a signed receipt across them.
 */
class FaxTest {
    private static String lines(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    private static final class Tray implements FaxInbox {
        final List<ReceivedFax> faxes = new ArrayList<>();

        @Override
        public String admit(String from, boolean verified) {
            return null;
        }

        @Override
        public String stored(String from, String id) {
            return faxes.stream().filter(f -> f.id().equals(id)).map(f -> f.document().hash()).findFirst().orElse(null);
        }

        @Override
        public boolean store(ReceivedFax fax) {
            return faxes.add(fax);
        }
    }

    private static int telephone(NetworkWorld net, NodePos at, String number, String domain, String exchange,
            String account) {
        int host = net.engine.phones().hostId(at);
        net.engine.phones().configure(host, new PhoneConfig(number, domain, exchange, account,
                (account + "-pw").getBytes(StandardCharsets.UTF_8)));
        return host;
    }

    @Test
    void aFaxCrossesTwoExchangesWithASignedReceipt() {
        var net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom());
        var router = NetworkWorld.at(0, 0, 0);
        net.device(router, NodeKind.ROUTER);
        for (var x = 1; x <= 6; x++) {
            net.cable(NetworkWorld.at(-x, 0, 0));
            net.cable(NetworkWorld.at(x, 0, 0));
        }
        net.device(NetworkWorld.at(6, 0, 1), NodeKind.REGISTRY);
        var acme = net.computer(4, NetworkWorld.at(-4, 0, 1));
        var names = net.computer(5, NetworkWorld.at(1, 0, 1));
        var other = net.computer(6, NetworkWorld.at(2, 0, 1));
        var near = NetworkWorld.at(-5, 0, 1);
        var far = NetworkWorld.at(4, 0, 1);
        net.device(near, NodeKind.PHONE);
        net.device(far, NodeKind.PHONE);

        var ports = net.engine.router(router).ports();
        var westGateway = ports.get(4).config().address().address().toString();
        var eastGateway = ports.get(5).config().address().address().toString();
        var west = westGateway.substring(0, westGateway.lastIndexOf('.') + 1);
        var east = eastGateway.substring(0, eastGateway.lastIndexOf('.') + 1);
        var acmeAddress = west + "5";
        var namesAddress = east + "3";
        var otherAddress = east + "4";

        BiFunction<String, String, String> configure = (address, gateway) ->
                "assert(trunkline.configure('eth0', {mode='static', address='%s/24', gateway='%s', dns={'%s'}}))\n"
                        .formatted(address, gateway, namesAddress);
        names.run(configure.apply(namesAddress, eastGateway) + lines(
                "local h = fs.open('/etc/dnsd.cfg', 'w')",
                "h.write(textutils.serialise({recursive=false, zones={",
                "  ['acme.craft']={{name='pbx', type='A', value='" + acmeAddress + "'},",
                "    {name='_phone._datagram', type='SRV', value='pbx', port=5060}},",
                "  ['other.craft']={{name='pbx', type='A', value='" + otherAddress + "'},",
                "    {name='_phone._datagram', type='SRV', value='pbx', port=5060}}}}))",
                "h.close()",
                "shell.run('dnsd')"));
        // Each exchange registers its domain, so that it holds the key, and pbxd init makes the certificate.
        BiFunction<String, String, String> exchange = (domain, commands) -> lines(
                "if not fs.exists('/etc/pbxd.cfg') then",
                "  local registry = require('trunkline.registry')",
                "  local ok, code, message",
                "  for _ = 1, 20 do ok, code, message = registry.register('" + domain + "') if ok then break end"
                        + " os.sleep(0.5) end",
                "  assert(ok, tostring(message))",
                "  shell.run('pbxd', 'init', '" + domain + "', '--signup', 'off', '--cert', 'on')",
                "  local pbx = require('pbx.server')",
                "  local config = assert(pbx.normalise(textutils.unserialise(require('trunkline.store')"
                        + ".read('/etc/pbxd.cfg'))))",
                "  local function ask(prompt) return (prompt:match('for (.+): ')) .. '-pw' end",
                "  for line in ([[" + commands + "]]):gmatch('[^;]+') do",
                "    local argv = {} for word in line:gmatch('%S+') do argv[#argv + 1] = word end",
                "    assert(pbx.admin(config, argv, ask))",
                "  end",
                "  local h = fs.open('/etc/pbxd.cfg', 'w') h.write(textutils.serialise(config)) h.close()",
                "end",
                "harness.put('cert', require('trunkline.secure').loadCert('" + domain + "') ~= nil)",
                "shell.run('pbxd')");
        acme.run(configure.apply(acmeAddress, westGateway) + exchange.apply("acme.craft", "add 200 office"));
        other.run(configure.apply(otherAddress, eastGateway) + exchange.apply("other.craft", "add 500 mill"));

        names.computer().turnOn();
        net.lua.runUntil(() -> net.engine.host(5).listening(53), Duration.ofSeconds(90));
        acme.computer().turnOn();
        other.computer().turnOn();
        net.lua.runUntil(() -> net.engine.host(4).listening(5060) && net.engine.host(6).listening(5060),
                Duration.ofSeconds(120));
        assertEquals(true, acme.value("cert"), acme.screen());

        int sender = telephone(net, near, "200", "acme.craft", acmeAddress, "office");
        int receiver = telephone(net, far, "500", "other.craft", otherAddress, "mill");
        var tray = new Tray();
        assertTrue(net.engine.faxes().attach(sender, new Tray()));
        assertTrue(net.engine.faxes().attach(receiver, tray));
        net.lua.runUntil(() -> net.engine.phones().status(sender).registered()
                && net.engine.phones().status(receiver).registered(), Duration.ofSeconds(90));

        var document = new FaxDocument("Order", List.of("Two sacks of flour", "Friday, please"));
        var results = new ArrayList<FaxResult>();
        net.engine.faxes().send(sender, UUID.randomUUID().toString(), "500@other.craft", document,
                System.currentTimeMillis(), results::add);
        net.lua.runUntil(() -> !results.isEmpty(), Duration.ofSeconds(90));

        assertEquals(null, results.getFirst().error());
        assertEquals(1, tray.faxes.size());
        var got = tray.faxes.getFirst();
        assertEquals(document.pages(), got.document().pages());
        assertEquals("200@acme.craft", got.from());
        assertTrue(got.verified(), "the sending exchange signed it");
        assertTrue(results.getFirst().receipt(), "the receiving exchange signed for it");
    }
}
