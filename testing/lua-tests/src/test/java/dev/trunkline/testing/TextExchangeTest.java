package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneMessage;
import dev.trunkline.core.phone.PhoneReply;
import dev.trunkline.core.phone.SignupRequest;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;

/**
 * Sign-up and text messages on real computers and the real engine: two exchanges running the shipped
 * {@code pbxd} on two networks, a name server, datagram clients written from the contract, and the shipped
 * {@code phone} program on a pocket-sized screen.
 */
class TextExchangeTest {
    private static final int WEST = 4;
    private static final int EAST = 5;
    private static final int ENTER = 257;

    private static final int ALICE = 1;
    private static final int BOB = 2;
    private static final int MALLORY = 3;
    private static final int ACME = 4;
    private static final int NAMES = 5;
    private static final int OTHER = 6;
    private static final int DAVE = 7;
    private static final int POCKET = 8;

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

    private int start(LuaNode node, String code) {
        var id = ++steps;
        node.computer().queueEvent("test_run", new Object[] { id, code });
        return id;
    }

    private static void finish(NetworkWorld net, LuaNode node, int id) {
        net.lua.runUntil(() -> node.value("result" + id) != null, Duration.ofSeconds(120));
        assertEquals("ok", node.value("result" + id), node.screen());
    }

    private void run(NetworkWorld net, LuaNode node, String code) {
        finish(net, node, start(node, code));
    }

    private static String screen(LuaNode node) {
        var window = node.value("screen");
        return window != null ? (String) window : node.screen();
    }

    private static void shows(NetworkWorld net, LuaNode node, String text) {
        try {
            until(net, () -> screen(node).contains(text));
        } catch (AssertionError e) {
            throw new AssertionError("Screen never showed '" + text + "':\n" + screen(node), e);
        }
    }

    private static void press(NetworkWorld net, LuaNode node, String letter) {
        node.computer().queueEvent("char", new Object[] { letter });
        net.lua.step();
        net.lua.step();
    }

    private static void key(NetworkWorld net, LuaNode node, int code) {
        node.computer().queueEvent("key", new Object[] { code, false });
        net.lua.step();
        net.lua.step();
    }

    private static void type(NetworkWorld net, LuaNode node, String text) {
        node.computer().queueEvent("paste", new Object[] { text });
        key(net, node, ENTER);
    }

    @TestFactory
    Stream<DynamicNode> signupAndTextsBetweenRealComputers() {
        var net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom());
        var router = NetworkWorld.at(0, 0, 0);
        net.device(router, NodeKind.ROUTER);
        for (var x = 1; x <= 6; x++) {
            net.cable(NetworkWorld.at(-x, 0, 0));
            net.cable(NetworkWorld.at(x, 0, 0));
        }
        var alice = net.computer(ALICE, NetworkWorld.at(-1, 0, 1));
        var bob = net.computer(BOB, NetworkWorld.at(-2, 0, 1));
        var mallory = net.computer(MALLORY, NetworkWorld.at(-3, 0, 1));
        var acme = net.computer(ACME, NetworkWorld.at(-4, 0, 1));
        var pocket = net.computer(POCKET, NetworkWorld.at(-5, 0, 1));
        var names = net.computer(NAMES, NetworkWorld.at(1, 0, 1));
        var other = net.computer(OTHER, NetworkWorld.at(2, 0, 1));
        var dave = net.computer(DAVE, NetworkWorld.at(3, 0, 1));
        // A telephone run by the mod, which uses the same client as the cellphone.
        var blockAt = NetworkWorld.at(-6, 0, 1);
        net.device(blockAt, NodeKind.PHONE);

        var ports = net.engine.router(router).ports();
        var westGateway = ports.get(WEST).config().address().address().toString();
        var eastGateway = ports.get(EAST).config().address().address().toString();
        var west = westGateway.substring(0, westGateway.lastIndexOf('.') + 1);
        var east = eastGateway.substring(0, eastGateway.lastIndexOf('.') + 1);
        var acmeAddress = west + "5";
        var namesAddress = east + "3";
        var otherAddress = east + "4";

        BiFunction<String, String, String> configure = (address, gateway) ->
                "assert(trunkline.configure('eth0', {mode='static', address='%s/24', gateway='%s', dns={'%s'}}))\n"
                        .formatted(address, gateway, namesAddress);
        var client = PureLuaTest.resource("support/textclient.lua");

        names.run(configure.apply(namesAddress, eastGateway) + lines(
                "local h = fs.open('/etc/dnsd.cfg', 'w')",
                "h.write(textutils.serialise({recursive=false, zones={",
                "  ['acme.craft']={{name='pbx', type='A', value='" + acmeAddress + "'},",
                "    {name='_phone._datagram', type='SRV', value='pbx', port=5060}},",
                "  ['other.craft']={{name='pbx', type='A', value='" + otherAddress + "'},",
                "    {name='_phone._datagram', type='SRV', value='pbx', port=5060}}}}))",
                "h.close()",
                "shell.run('dnsd')"));
        BiFunction<String, String, String> exchange = (domain, commands) -> lines(
                "if not fs.exists('/etc/pbxd.cfg') then",
                "  local pbx = require('pbx.server')",
                "  local config = assert(pbx.normalise({domain='" + domain + "', expires=600}))",
                "  local function ask(prompt) return (prompt:match('for (.+): ')) .. '-pw' end",
                "  for line in ([[" + commands + "]]):gmatch('[^;]+') do",
                "    local argv = {} for word in line:gmatch('%S+') do argv[#argv + 1] = word end",
                "    assert(pbx.admin(config, argv, ask))",
                "  end",
                "  local h = fs.open('/etc/pbxd.cfg', 'w') h.write(textutils.serialise(config)) h.close()",
                "end",
                "shell.run('pbxd')");
        acme.run(configure.apply(acmeAddress, westGateway) + exchange.apply("acme.craft",
                "add 200 alice; add 201 bob; signup on; signup range 1000 1009; signup limit 2"));
        other.run(configure.apply(otherAddress, eastGateway) + exchange.apply("other.craft", "add 500 dave"));
        for (var entry : List.of(List.of(alice, west + "2"), List.of(bob, west + "3"), List.of(mallory, west + "4"))) {
            var node = (LuaNode) entry.get(0);
            node.run(configure.apply((String) entry.get(1), westGateway) + "EXCHANGE = '" + acmeAddress + "'\n"
                    + client);
        }
        dave.run(configure.apply(east + "5", eastGateway) + "EXCHANGE = '" + otherAddress + "'\n" + client);
        pocket.run(configure.apply(west + "6", westGateway) + lines(
                "local screen = window.create(term.current(), 1, 1, 26, 20)",
                "term.redirect(screen)",
                "parallel.waitForAll(function()",
                "  shell.run('phone', 'signup', 'acme.craft', 'Pocket')",
                "  while true do",
                "    shell.run('phone')",
                "    local _, command = os.pullEvent('test_command')",
                "    term.clear() term.setCursorPos(1, 1)",
                "    shell.run(command)",
                "    harness.put('ran', command)",
                "    os.pullEvent('test_open')",
                "  end",
                "end, function()",
                "  while true do",
                "    local rows = {}",
                "    for y = 1, 20 do rows[y] = screen.getLine(y) end",
                "    harness.put('screen', table.concat(rows, '\\n'))",
                "    local udp = {}",
                "    for _, s in ipairs(trunkline.sockets()) do",
                "      if s.type == 'datagram' then udp[#udp + 1] = s.localPort end",
                "    end",
                "    harness.put('ports', table.concat(udp, ' '))",
                "    os.sleep(0.1)",
                "  end",
                "end)"));

        List<DynamicNode> cases = List.of(
                step("devices sign up and log in with the number they are given", () -> {
                    names.computer().turnOn();
                    until(net, () -> net.engine.host(NAMES).listening(53));
                    acme.computer().turnOn();
                    other.computer().turnOn();
                    until(net, () -> net.engine.host(ACME).listening(5060) && net.engine.host(OTHER).listening(5060));
                    for (var node : List.of(alice, bob, mallory, dave)) node.computer().turnOn();
                    until(net, () -> Stream.of(alice, bob, mallory, dave).allMatch(n -> n.value("agent") != null));
                    run(net, alice, "local r = signup('alice-secret') assert(r.m == 'OK' and r.number == '1000'"
                            + " and r.account == '1000' and r.domain == 'acme.craft', textutils.serialise(r))"
                            + " assert(register('1000', 'acme.craft', '1000', 'alice-secret').m == 'OK')");
                    run(net, bob, "local r = signup('bob-secret') assert(r.number == '1001')"
                            + " assert(register('1001', 'acme.craft', '1001', 'bob-secret').m == 'OK')");
                    run(net, dave, "assert(signup('dave-secret').code == 'closed')"
                            + " assert(register('500', 'other.craft', 'dave', 'dave-pw').m == 'OK')");
                }),
                step("sign-up refuses a taken account and a third number for one computer", () ->
                        run(net, mallory, "assert(signup('m1', 'alice').code == 'exists')"
                                + " assert(signup('m1').number == '1002') assert(signup('m2').number == '1003')"
                                + " assert(signup('m3').code == 'rate_limited')")),
                step("a message is delivered to a recipient who is there", () -> {
                    var sent = start(alice, "local r = text('1000@acme.craft', '1001', 'hello bob \\195\\169')"
                            + " assert(r.m == 'OK' and r.state == 'delivered', textutils.serialise(r))");
                    run(net, bob, "local m = expect() assert(m.from == '1000@acme.craft', m.from)"
                            + " assert(m.text == 'hello bob \\195\\169', m.text)");
                    finish(net, alice, sent);
                }),
                step("forged senders are refused, locally and from another domain", () -> {
                    run(net, mallory, "assert(text('1000', '1001', 'x').code == 'denied')"
                            + " assert(text('200@acme.craft', '1001', 'x').code == 'denied')"
                            + " assert(text('500@other.craft', '1001', 'x').code == 'denied')");
                    run(net, bob, "local ok = pcall(expect, 3) assert(not ok, 'a forged message arrived')");
                }),
                step("messages cross domains in both directions", () -> {
                    var sent = start(alice, "local r = text('1000', '500@other.craft', 'to dave')"
                            + " assert(r.state == 'delivered', textutils.serialise(r))");
                    run(net, dave, "local m = expect() assert(m.from == '1000@acme.craft' and m.text == 'to dave')");
                    finish(net, alice, sent);
                    sent = start(dave, "local r = text('500', '1000@acme.craft', 'to alice')"
                            + " assert(r.state == 'delivered', textutils.serialise(r))");
                    run(net, alice, "local m = expect() assert(m.from == '500@other.craft' and m.text == 'to alice')");
                    finish(net, dave, sent);
                    run(net, alice, "assert(text('1000', '999@other.craft', 'x').code == 'not_found')");
                }),
                step("a flooding computer is limited and everybody else is still served", () -> {
                    run(net, mallory, "assert(register('1002', 'acme.craft', '1002', 'm1').m == 'OK')"
                            + " for i = 1, 300 do raw({v=1, m='MESSAGE', call=id(), seq=1, id=id(), from='1002',"
                            + " to='1003', text='spam'}) if i % 50 == 0 then os.sleep(0.1) end end os.sleep(5) drain()");
                    var sent = start(alice, "os.sleep(1) assert(text('1000', '1001', 'still works').state"
                            + " == 'delivered')");
                    run(net, bob, "assert(expect().text == 'still works')");
                    finish(net, alice, sent);
                    run(net, mallory, "os.sleep(3) local r = text('1002', '1003', 'more')"
                            + " assert(r.code == 'rate_limited', textutils.serialise(r))");
                }),
                step("a number holds 50 waiting messages and no more", () -> {
                    // 201 is bob's number at the exchange and nobody logs in as it.
                    run(net, alice, "os.sleep(61) for i = 1, 20 do local r = text('1000', '201', 'a' .. i)"
                            + " assert(r.state == 'stored', i .. textutils.serialise(r)) end");
                    run(net, bob, "for i = 1, 20 do assert(text('1001', '201', 'b' .. i).state == 'stored') end");
                    run(net, mallory, "os.sleep(5) for i = 1, 10 do assert(text('1002', '201', 'm' .. i).state"
                            + " == 'stored') end local r = text('1002', '201', 'one too many')"
                            + " assert(r.code == 'full', textutils.serialise(r))");
                }),
                step("after a restart the sign-ups and waiting messages are still there, and are delivered", () -> {
                    acme.computer().reboot();
                    until(net, () -> !net.engine.host(ACME).listening(5060));
                    until(net, () -> net.engine.host(ACME).listening(5060));
                    run(net, mallory, "os.sleep(2) assert(text('1002', '201', 'still full').code == 'full')");
                    run(net, bob, "drain() assert(register('201', 'acme.craft', 'bob', 'bob-pw').m == 'OK')"
                            + " local got = {} for i = 1, 50 do got[i] = expect().text end"
                            + " assert(got[1] == 'a1' and got[20] == 'a20' and got[21] == 'b1' and got[50] == 'm10',"
                            + " table.concat(got, ' '))");
                    run(net, bob, "assert(register('1001', 'acme.craft', '1001', 'bob-secret').m == 'OK')");
                }),
                step("the owner lists and removes waiting messages and self-registered numbers", () -> {
                    // Clear out what the flood left for 1003.
                    press(net, acme, ":");
                    type(net, acme, "messages clear 1003");
                    shows(net, acme, "Removed ");
                    type(net, acme, "");
                    run(net, alice, "os.sleep(2) assert(text('1000', '1003', 'never read').state == 'stored')");
                    press(net, acme, ":");
                    type(net, acme, "messages");
                    shows(net, acme, "1000@acme.craft > 1003");
                    type(net, acme, "");
                    type(net, acme, "");
                    press(net, acme, ":");
                    type(net, acme, "remove 1003");
                    shows(net, acme, "Removed self-registered 1003");
                    type(net, acme, "");
                    run(net, mallory, "os.sleep(1) assert(register('1003', 'acme.craft', '1003', 'm2').code"
                            + " == 'denied')");
                    run(net, alice, "assert(text('1000', '1003', 'gone').code == 'not_found')");
                }),
                step("the phone program signs up on a 26x20 screen and shows a text as it arrives", () -> {
                    pocket.computer().turnOn();
                    shows(net, pocket, "Phone 1004@acme.craft");
                    shows(net, pocket, "Registered");
                    shows(net, pocket, "T texts");
                    var sent = start(alice, "drain() local r = text('1000', '1004', 'lunch at the farm?')"
                            + " assert(r.state == 'delivered', textutils.serialise(r))");
                    finish(net, alice, sent);
                    shows(net, pocket, "1 new text: press T");
                }),
                step("the phone program ignores a message which does not come from its exchange", () -> {
                    var udpPorts = (String) pocket.value("ports");
                    run(net, mallory, "for port in ('" + udpPorts + "'):gmatch('%d+') do raw({v=1, m='MESSAGE',"
                            + " call=id(), seq=1, id=id(), from='1000@acme.craft', to='1004@acme.craft',"
                            + " text='FORGED'}, tonumber(port), '" + west + "6') end os.sleep(3)");
                    assertTrue(!udpPorts.isBlank(), "the program listens on no port");
                    assertTrue(screen(pocket).contains("1 new text: press T"), screen(pocket));
                }),
                step("the text is read, replied to and deleted", () -> {
                    press(net, pocket, "t");
                    shows(net, pocket, ">* 1000@acme.craft");
                    key(net, pocket, ENTER);
                    shows(net, pocket, "lunch at the farm?");
                    shows(net, pocket, "R reply");
                    press(net, pocket, "r");
                    shows(net, pocket, "Text:");
                    type(net, pocket, "yes, noon");
                    run(net, alice, "local m = expect() assert(m.from == '1004@acme.craft' and m.text == 'yes, noon')");
                    shows(net, pocket, "Delivered");
                    press(net, pocket, "d");
                    shows(net, pocket, "Deleted");
                    shows(net, pocket, "> 1000@acme.craft");
                }),
                step("a new text to somebody away is shown as waiting at the exchange", () -> {
                    press(net, pocket, "n");
                    shows(net, pocket, "number@domain");
                    type(net, pocket, "200");
                    type(net, pocket, "call me");
                    shows(net, pocket, "Waiting at the");
                    press(net, pocket, "b");
                    press(net, pocket, "q");
                    shows(net, pocket, "Texts wait at the");
                }),
                step("texts sent while the program is closed wait, and 'phone texts' fetches them", () -> {
                    run(net, alice, "drain() local r = text('1000', '1004', 'you were out')"
                            + " assert(r.state == 'stored', textutils.serialise(r))");
                    pocket.computer().queueEvent("test_command", new Object[] { "phone texts" });
                    // Wrapped to the 26 columns.
                    shows(net, pocket, "were out");
                    until(net, () -> "phone texts".equals(pocket.value("ran")));
                    pocket.computer().queueEvent("test_open", null);
                    shows(net, pocket, "Phone 1004@acme.craft");
                    press(net, pocket, "q");
                    shows(net, pocket, "Phone closed");
                    pocket.computer().queueEvent("test_command", new Object[] { "phone send 200 from the shell" });
                    shows(net, pocket, "Waiting at the");
                }),
                step("the mod's own phone signs up and exchanges texts with computers", () -> {
                    var phones = net.engine.phones();
                    var block = phones.hostId(blockAt);
                    until(net, () -> net.engine.builtinHost(blockAt).interfaces().getFirst().address() != null);
                    var received = new CopyOnWriteArrayList<PhoneMessage>();
                    var replies = new CopyOnWriteArrayList<PhoneReply>();
                    phones.receiveMessages(block, received::add);
                    var password = "made-by-the-phone".getBytes(StandardCharsets.US_ASCII);
                    var salt = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
                    // Its name server comes from DHCP and does not know the test domains, so it is given the address.
                    phones.signUp(block, acmeAddress, new SignupRequest(null, salt, 2000,
                            Crypto.passwordHash(password, salt, 2000), "Desk"), replies::add);
                    until(net, () -> !replies.isEmpty());
                    var signed = replies.removeFirst();
                    assertTrue(signed.ok() && "acme.craft".equals(signed.domain()), signed.toString());
                    phones.configure(block, new PhoneConfig(signed.number(), signed.domain(), acmeAddress,
                            signed.account(), password));
                    until(net, () -> phones.status(block).registered());

                    // A two-byte and a four-byte character, written by a computer and read by the mod.
                    run(net, alice, "drain() assert(register('1000', 'acme.craft', '1000', 'alice-secret').m == 'OK')"
                            + " local r = text('1000', '" + signed.number() + "', 'caf\\195\\169 \\240\\159\\153\\130')"
                            + " assert(r.state == 'delivered', textutils.serialise(r))");
                    until(net, () -> !received.isEmpty());
                    var message = received.removeFirst();
                    assertEquals("1000@acme.craft", message.from());
                    assertEquals("caf\u00e9 \ud83d\ude42", message.text());
                    assertTrue(message.fromExchange(), "not recognised as coming from its exchange");

                    phones.sendMessage(block, "0000aaaa-0000-0001", "1000", "gr\u00fc\u00df \ud83d\ude42",
                            System.currentTimeMillis(), replies::add);
                    run(net, alice, "local m = expect() assert(m.from == '" + signed.number() + "@acme.craft', m.from)"
                            + " assert(require('trunkline.phone').joinSurrogates(m.text) == 'gr\\195\\188\\195\\159 \\240\\159\\153\\130', m.text)");
                    until(net, () -> !replies.isEmpty());
                    assertEquals("delivered", replies.removeFirst().state());

                    phones.sendMessage(block, "0000aaaa-0000-0002", "500@other.craft", "across",
                            System.currentTimeMillis(), replies::add);
                    run(net, dave, "drain() register('500', 'other.craft', 'dave', 'dave-pw')"
                            + " local m = expect() assert(m.text == 'across' and m.from == '" + signed.number()
                            + "@acme.craft', textutils.serialise(m))");
                    until(net, () -> !replies.isEmpty());
                    var across = replies.removeFirst();
                    assertTrue(across.ok(), across.toString());
                }));
        return cases.stream().onClose(net::close);
    }
}
