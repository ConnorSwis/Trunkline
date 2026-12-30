package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dev.trunkline.core.graph.NodeKind;
import java.time.Duration;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;

/**
 * Verified callers and texts between two exchanges with certificates, on real computers, the real engine and
 * a real registry, and an impostor who copies a contact's number and name.
 */
class CallerIdTest {
    private static final int ALICE = 1;
    private static final int BOB = 2;
    private static final int MALLORY = 3;
    private static final int ACME = 4;
    private static final int NAMES = 5;
    private static final int OTHER = 6;
    private static final int DAVE = 7;

    private int steps;

    private static DynamicNode step(String name, Executable body) {
        return dynamicTest(name, body);
    }

    private static String lines(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    private static void until(NetworkWorld net, BooleanSupplier done) {
        net.lua.runUntil(done, Duration.ofSeconds(90));
    }

    private void run(NetworkWorld net, LuaNode node, String code) {
        var id = start(node, code);
        finish(net, node, id);
    }

    private int start(LuaNode node, String code) {
        var id = ++steps;
        node.computer().queueEvent("test_run", new Object[] { id, code });
        return id;
    }

    private static void finish(NetworkWorld net, LuaNode node, int id) {
        net.lua.runUntil(() -> node.value("result" + id) != null, Duration.ofSeconds(120));
        assertEquals("ok", node.value("result" + id), node.screen());
    }

    @TestFactory
    Stream<DynamicNode> verifiedCallersAndTextsAcrossTwoExchanges() {
        var net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom());
        var router = NetworkWorld.at(0, 0, 0);
        net.device(router, NodeKind.ROUTER);
        for (var x = 1; x <= 6; x++) {
            net.cable(NetworkWorld.at(-x, 0, 0));
            net.cable(NetworkWorld.at(x, 0, 0));
        }
        net.device(NetworkWorld.at(6, 0, 1), NodeKind.REGISTRY);
        var alice = net.computer(ALICE, NetworkWorld.at(-1, 0, 1));
        var bob = net.computer(BOB, NetworkWorld.at(-2, 0, 1));
        var mallory = net.computer(MALLORY, NetworkWorld.at(-3, 0, 1));
        var acme = net.computer(ACME, NetworkWorld.at(-4, 0, 1));
        var names = net.computer(NAMES, NetworkWorld.at(1, 0, 1));
        var other = net.computer(OTHER, NetworkWorld.at(2, 0, 1));
        var dave = net.computer(DAVE, NetworkWorld.at(3, 0, 1));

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
        var agent = PureLuaTest.resource("support/phoneagent.lua");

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
        acme.run(configure.apply(acmeAddress, westGateway) + exchange.apply("acme.craft", "add 200 alice; add 201 bob"));
        other.run(configure.apply(otherAddress, eastGateway) + exchange.apply("other.craft", "add 500 dave"));
        alice.run(configure.apply(west + "2", westGateway) + agent);
        bob.run(configure.apply(west + "3", westGateway) + agent);
        mallory.run(configure.apply(west + "4", westGateway) + agent);
        dave.run(configure.apply(east + "5", eastGateway) + agent);

        BiFunction<String, String, String> setup = (number, domain) -> {
            var account = number.equals("200") ? "alice" : number.equals("201") ? "bob" : "dave";
            return "setup({number='%s', domain='%s', account='%s', password='%s-pw'}) registered()"
                    .formatted(number, domain, account, account);
        };

        List<DynamicNode> cases = List.of(
                step("two exchanges start with certificates, and their phones register", () -> {
                    names.computer().turnOn();
                    until(net, () -> net.engine.host(NAMES).listening(53));
                    acme.computer().turnOn();
                    other.computer().turnOn();
                    until(net, () -> net.engine.host(ACME).listening(5060) && net.engine.host(OTHER).listening(5060));
                    assertEquals(true, acme.value("cert"), acme.screen());
                    assertEquals(true, other.value("cert"), other.screen());
                    for (var node : List.of(alice, bob, mallory, dave)) node.computer().turnOn();
                    until(net, () -> Stream.of(alice, bob, mallory, dave).allMatch(n -> n.value("agent") != null));
                    run(net, alice, setup.apply("200", "acme.craft"));
                    run(net, bob, setup.apply("201", "acme.craft"));
                    run(net, dave, setup.apply("500", "other.craft"));
                }),
                step("a call inside one exchange is verified", () -> {
                    var call = start(alice, "assert(phone.dial('201'))");
                    finish(net, alice, call);
                    run(net, bob, "local s = state('ringing_in') assert(s.verified == true, textutils.serialise(s))"
                            + " assert(s.peer == '200@acme.craft', s.peer)"
                            + " assert(phone.describe(s, {contacts={{name='Alice', target='200@acme.craft'}}})[2]"
                            + " == 'From [verified] Alice (200@acme.craft)') phone.hangup()");
                    run(net, alice, "ended('declined') idle()");
                    run(net, bob, "idle()");
                }),
                step("a call to another exchange is verified", () -> {
                    run(net, alice, "assert(phone.dial('500@other.craft'))");
                    run(net, dave, "local s = state('ringing_in') assert(s.verified == true, textutils.serialise(s))"
                            + " assert(s.peer == '200@acme.craft', s.peer) phone.hangup()");
                    run(net, alice, "ended('declined') idle()");
                    run(net, dave, "idle()");
                }),
                step("an impostor with a contact's number and name is shown as a claim only", () -> {
                    // Mallory has no account: it calls itself alice and rings bob directly.
                    run(net, mallory, "setup({number='200', domain='acme.craft'})"
                            + " assert(phone.dial('ip:" + west + "3'))");
                    run(net, bob, "local s = state('ringing_in') assert(not s.verified, textutils.serialise(s))"
                            + " local data = {contacts={{name='Alice', target='200@acme.craft'}}}"
                            + " assert(phone.describe(s, data)[2] == 'From Unverified: claims to be 200@acme.craft',"
                            + " phone.describe(s, data)[2]) phone.hangup()");
                    run(net, mallory, "idle() setup({number='200', domain='evil.craft'}) idle()");
                    run(net, bob, "idle()");
                }),
                step("texts across exchanges and inside one arrive verified", () -> {
                    var got = start(dave, "local got local done = false phone.receiveTexts({number='500',"
                            + " domain='other.craft', account='dave'}, 'dave-pw', function(e) got = e done = true"
                            + " return true end, function() return done end)"
                            + " assert(got.verified == true, textutils.serialise(got))"
                            + " assert(got.peer == '200@acme.craft' and got.text == 'h\\195\\169llo \\240\\159\\153\\130',"
                            + " got.text)");
                    run(net, alice, "os.sleep(2) local state, code, message = phone.sendText({number='200',"
                            + " domain='acme.craft', account='alice', password='alice-pw'}, '500@other.craft',"
                            + " 'h\\195\\169llo \\240\\159\\153\\130') assert(state, tostring(code))");
                    finish(net, dave, got);
                    var local = start(bob, "local got local done = false phone.receiveTexts({number='201',"
                            + " domain='acme.craft', account='bob'}, 'bob-pw', function(e) got = e done = true"
                            + " return true end, function() return done end)"
                            + " assert(got.verified == true, textutils.serialise(got))");
                    run(net, alice, "os.sleep(2) assert(phone.sendText({number='200', domain='acme.craft',"
                            + " account='alice', password='alice-pw'}, '201', 'lunch?'))");
                    finish(net, bob, local);
                }));
        return cases.stream().onClose(net::close);
    }
}
