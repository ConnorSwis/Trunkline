package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.luabridge.TrunklineLuaApi;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;

/**
 * The exchange and the phone programs on real computers, the real engine and its real telephones: two
 * networks joined by a router, a name server, two exchanges running the shipped {@code pbxd}, scripted phone
 * users, the shipped {@code phone} program on a pocket-sized screen and a phone block.
 *
 * <p>Answering and consenting are done through the Java {@code Phones} interface, which stands for the
 * in-game prompt: no Lua code can do either.
 */
class PbxTest {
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
        net.lua.runUntil(done, Duration.ofSeconds(60));
    }

    /** Runs a chunk on an agent computer and fails unless it completes without an error. */
    private void run(NetworkWorld net, LuaNode node, String code) {
        var id = ++steps;
        node.computer().queueEvent("test_run", new Object[] { id, code });
        net.lua.runUntil(() -> node.value("result" + id) != null, Duration.ofSeconds(90));
        assertEquals("ok", node.value("result" + id), node.screen());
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

    private static void type(NetworkWorld net, LuaNode node, String text) {
        node.computer().queueEvent("paste", new Object[] { text });
        node.computer().queueEvent("key", new Object[] { ENTER, false });
        net.lua.step();
    }

    private static PhoneState state(NetworkWorld net, int host) {
        return net.engine.phones().status(host).state();
    }

    /** The person at {@code host} accepts the in-game prompt for the ringing call. */
    private static void answer(NetworkWorld net, int host) {
        until(net, () -> state(net, host) == PhoneState.RINGING_IN);
        assertTrue(net.engine.phones().answer(host, net.engine.phones().status(host).callId()));
    }

    /** The person at {@code host} confirms the prompt for a call their program dialled. */
    private static void confirm(NetworkWorld net, int host) {
        assertTrue(net.engine.phones().confirm(host, net.engine.phones().status(host).callId()));
    }

    private static void talking(NetworkWorld net, int first, int second) {
        until(net, () -> net.engine.phones().activeCalls().stream().anyMatch(call ->
                call.first().hostId() == first && call.second().hostId() == second
                        || call.first().hostId() == second && call.second().hostId() == first));
    }

    @TestFactory
    Stream<DynamicNode> exchangeCoreAndPhoneHelpers() {
        return suite("suites/pbx.lua");
    }

    /** The exchange's hook, the identity fix, and texts handled once and answered within limits. */
    @TestFactory
    Stream<DynamicNode> exchangeHook() {
        return suite("suites/pbx_hook.lua");
    }

    /** Writing SIM cards: the login at the exchange, the next free number, and taking back what failed. */
    @TestFactory
    Stream<DynamicNode> writingSimCards() {
        return suite("suites/sim.lua");
    }

    private static Stream<DynamicNode> suite(String name) {
        List<DynamicNode> cases = new ArrayList<>();
        try (var world = new LuaWorld(LuaWorld.exampleRom())) {
            var node = world.computer(1).addApi(new TrunklineLuaApi())
                    .run(PureLuaTest.resource("support/suite.lua") + "\n" + PureLuaTest.resource(name));
            world.runPrograms(Duration.ofSeconds(180));
            for (var i = 1; node.value("case%03d".formatted(i)) != null; i++) {
                var failure = node.value("fail%03d".formatted(i));
                cases.add(dynamicTest((String) node.value("case%03d".formatted(i)), () -> assertNull(failure)));
            }
        }
        assertFalse(cases.isEmpty(), "no cases ran");
        return cases.stream();
    }

    /** Sign-up and text messages of the exchange core: limits, forgery, storage, restart and admin. */
    @TestFactory
    Stream<DynamicNode> exchangeSignupAndMessages() {
        return suite("suites/pbx_messages.lua");
    }

    @TestFactory
    Stream<DynamicNode> twoExchangesAndRealPhones() {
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
        // The shipped admin commands write the settings, then the shipped daemon runs until terminated.
        BiFunction<String, String, String> exchange = (domain, commands) -> lines(
                "if not fs.exists('/etc/pbxd.cfg') then",
                "  local pbx = require('pbx.server')",
                "  local config = assert(pbx.normalise({domain='" + domain + "', expires=10, ringSeconds=5}))",
                "  local function ask(prompt) return (prompt:match('for (.+): ')) .. '-pw' end",
                "  for line in ([[" + commands + "]]):gmatch('[^;]+') do",
                "    local argv = {} for word in line:gmatch('%S+') do argv[#argv + 1] = word end",
                "    assert(pbx.admin(config, argv, ask))",
                "  end",
                "  local h = fs.open('/etc/pbxd.cfg', 'w') h.write(textutils.serialise(config)) h.close()",
                "end",
                "local runs = 0",
                "while true do",
                "  shell.run('pbxd')",
                "  runs = runs + 1",
                "  harness.put('stopped', runs)",
                "  os.pullEvent('test_restart')",
                "end");
        acme.run(configure.apply(acmeAddress, westGateway) + exchange.apply("acme.craft",
                "add 200 alice; add 201 bob; add 202 kitchen; add 203 carol; add 666 mallory;"
                        + "name 200 Alice; name 201 Bob; group 600 201 500@other.craft; name 600 Helpdesk;"
                        + "trunk 9 other.craft"));
        other.run(configure.apply(otherAddress, eastGateway) + exchange.apply("other.craft", "add 500 dave"));
        alice.run(configure.apply(west + "2", westGateway) + agent);
        bob.run(configure.apply(west + "3", westGateway) + agent);
        mallory.run(configure.apply(west + "4", westGateway) + agent);
        dave.run(configure.apply(east + "5", eastGateway) + agent);
        pocket.run(configure.apply(west + "6", westGateway) + lines(
                "local screen = window.create(term.current(), 1, 1, 26, 20)",
                "term.redirect(screen)",
                "local h = fs.open('/.trunkline/phone.cfg', 'w')",
                "h.write(textutils.serialise({contacts={}, history={},",
                "  settings={number='203', domain='acme.craft', account='carol', password='carol-pw'}}))",
                "h.close()",
                "parallel.waitForAll(function()",
                "  shell.run('phone')",
                "  harness.put('exited', true)",
                "end, function()",
                "  while true do",
                "    local rows = {}",
                "    for y = 1, 20 do rows[y] = screen.getLine(y) end",
                "    harness.put('screen', table.concat(rows, '\\n'))",
                "    os.sleep(0.1)",
                "  end",
                "end)"));

        var block = new int[1];
        var phones = net.engine.phones();

        List<DynamicNode> cases = List.of(
                step("phones register by challenge login, a computer's by SRV and a phone block's by address", () -> {
                    names.computer().turnOn();
                    until(net, () -> net.engine.host(NAMES).listening(53));
                    acme.computer().turnOn();
                    other.computer().turnOn();
                    until(net, () -> net.engine.host(ACME).listening(5060) && net.engine.host(OTHER).listening(5060));
                    for (var node : List.of(alice, bob, mallory, dave)) node.computer().turnOn();
                    until(net, () -> Stream.of(alice, bob, mallory, dave).allMatch(n -> n.value("agent") != null));
                    run(net, alice, "setup{number='200', domain='acme.craft', account='alice', password='alice-pw'}"
                            + " registered()");
                    run(net, bob, "setup{number='201', domain='acme.craft', account='bob', password='bob-pw'}"
                            + " registered()");
                    run(net, dave, "setup{number='500', domain='other.craft', account='dave', password='dave-pw'}"
                            + " registered()");
                    block[0] = phones.hostId(blockAt);
                    phones.configure(block[0], new PhoneConfig("202", "acme.craft", acmeAddress, "kitchen",
                            "kitchen-pw".getBytes(StandardCharsets.UTF_8)));
                    until(net, () -> phones.status(block[0]).registered());
                    shows(net, acme, "Registered  3");
                }),
                step("call by number: it rings, needs both people, and hangs up", () -> {
                    run(net, alice, "assert(phone.dial('201'))");
                    run(net, bob, "local s = state('ringing_in') assert(s.peer == '200@acme.craft', s.peer)"
                            + " assert(s.peerAddress == '" + west + "2', s.peerAddress) assert(s.awaitingConsent)");
                    assertTrue(phones.activeCalls().isEmpty());
                    answer(net, BOB);
                    run(net, alice, "local s = state('active') assert(s.awaitingConsent, 'a program must not open a mic')");
                    talking(net, ALICE, BOB);
                    assertFalse(phones.activeCalls().getFirst().consented());
                    confirm(net, ALICE);
                    assertTrue(phones.activeCalls().getFirst().consented());
                    run(net, alice, "assert(phone.mute(true)) assert(phone.state().muted)");
                    run(net, alice, "phone.hangup()");
                    run(net, bob, "ended('hangup') state('idle')");
                    run(net, alice, "state('idle')");
                    assertTrue(phones.activeCalls().isEmpty());
                }),
                step("a phone block is called by its number", () -> {
                    run(net, alice, "assert(phone.dial('202'))");
                    answer(net, block[0]);
                    talking(net, ALICE, block[0]);
                    run(net, alice, "idle()");
                }),
                step("cross-domain call, by the other domain's SRV record", () -> {
                    run(net, alice, "assert(phone.dial('500@other.craft'))");
                    run(net, dave, "local s = state('ringing_in') assert(s.peer == '200@acme.craft', s.peer)");
                    answer(net, DAVE);
                    talking(net, ALICE, DAVE);
                    run(net, alice, "idle()");
                    run(net, dave, "idle()");
                }),
                step("cross-domain call, by the exchange's trunk prefix", () -> {
                    run(net, alice, "assert(phone.dial('9500'))");
                    answer(net, DAVE);
                    talking(net, ALICE, DAVE);
                    run(net, alice, "idle()");
                    run(net, dave, "idle()");
                }),
                step("a busy number reports busy", () -> {
                    run(net, alice, "assert(phone.dial('201'))");
                    answer(net, BOB);
                    talking(net, ALICE, BOB);
                    // A second caller only waits (calls.md 2): a third is told that the number is busy.
                    run(net, dave, "assert(phone.dial('201@acme.craft')) state('ringing_out')");
                    var call = phones.dial(block[0], "201", true);
                    until(net, () -> state(net, block[0]) == PhoneState.BUSY);
                    assertEquals("busy", phones.status(block[0]).reason(), call);
                    assertEquals(PhoneState.ACTIVE, state(net, BOB));
                    run(net, dave, "idle()");
                    run(net, alice, "idle()");
                    run(net, bob, "idle()");
                }),
                step("no answer ends the call for both", () -> {
                    run(net, alice, "assert(phone.dial('201'))");
                    run(net, bob, "state('ringing_in') ended('cancelled', 20)");
                    run(net, alice, "ended('no_answer', 20) state('idle')");
                    run(net, bob, "state('idle')");
                }),
                step("a hunt group tries the next member, across exchanges, when the first declines", () -> {
                    run(net, alice, "assert(phone.dial('600'))");
                    run(net, bob, "state('ringing_in') phone.hangup()");
                    answer(net, DAVE);
                    talking(net, ALICE, DAVE);
                    run(net, alice, "idle()");
                    run(net, dave, "idle()");
                    run(net, bob, "idle()");
                }),
                step("a forward added on the running exchange applies to the next call", () -> {
                    press(net, acme, ":");
                    type(net, acme, "forward 201 202 fallback");
                    shows(net, acme, "201 forwards to 202 (fallback)");
                    type(net, acme, "");
                    run(net, alice, "assert(phone.dial('201'))");
                    run(net, bob, "state('ringing_in') phone.hangup()");
                    answer(net, block[0]);
                    talking(net, ALICE, block[0]);
                    run(net, alice, "idle()");
                    run(net, bob, "idle()");
                    press(net, acme, ":");
                    type(net, acme, "forward 201 off");
                    shows(net, acme, "201 is not forwarded");
                    type(net, acme, "");
                }),
                step("the directory lists named numbers and groups only", () ->
                        run(net, alice, "local list = assert(phone.directory({domain='acme.craft'}))"
                                + " local names = {} for _, e in ipairs(list) do names[#names + 1] = e.number .. '=' .. e.name end"
                                + " assert(table.concat(names, ',') == '200=Alice,201=Bob,600=Helpdesk',"
                                + " table.concat(names, ','))")),
                step("a wrong password does not register", () -> {
                    run(net, mallory, "setup{number='201', domain='acme.craft', account='bob', password='guess'}"
                            + " local s = await(function(x) return x.reason == 'denied' end) assert(not s.registered)");
                    run(net, alice, "assert(phone.dial('201'))");
                    answer(net, BOB);
                    talking(net, ALICE, BOB);
                    assertEquals(PhoneState.IDLE, state(net, MALLORY));
                    run(net, alice, "idle()");
                    run(net, bob, "idle()");
                }),
                step("a number cannot be hijacked with another account, nor claimed in a call", () -> {
                    run(net, mallory, "setup(nil) setup{number='201', domain='acme.craft', account='mallory',"
                            + " password='mallory-pw'} local s = await(function(x) return x.reason == 'denied' end)"
                            + " assert(not s.registered)");
                    run(net, mallory, "setup(nil) setup{number='200', domain='acme.craft', account='mallory',"
                            + " password='mallory-pw'} await(function(x) return x.reason == 'denied' end)"
                            + " assert(phone.dial('201')) ended('denied')");
                    assertEquals(PhoneState.IDLE, state(net, BOB));
                    run(net, mallory, "setup(nil) idle()");
                    // From the phone block: a telephone lets one address ring it only six times a minute.
                    phones.dial(block[0], "201", true);
                    answer(net, BOB);
                    talking(net, block[0], BOB);
                    run(net, bob, "idle()");
                    until(net, () -> state(net, block[0]) == PhoneState.IDLE);
                }),
                step("a registration which is not refreshed expires", () -> {
                    run(net, dave, "setup(nil) os.sleep(12)");
                    run(net, alice, "assert(phone.dial('500@other.craft')) ended('unavailable') state('idle')");
                    run(net, dave, "setup{number='500', domain='other.craft', account='dave', password='dave-pw'}"
                            + " registered()");
                }),
                step("the exchange restarts: calls fail while it is down and work again after", () -> {
                    acme.computer().queueEvent("terminate", null);
                    until(net, () -> acme.value("stopped") != null);
                    run(net, alice, "assert(phone.dial('201')) ended('timeout', 30) state('idle')");
                    acme.computer().queueEvent("test_restart", null);
                    until(net, () -> net.engine.host(ACME).listening(5060));
                    // A telephone which lost its exchange tries again every 30 seconds.
                    run(net, alice, "registered(60)");
                    run(net, bob, "registered(60)");
                    run(net, alice, "assert(phone.dial('201'))");
                    answer(net, BOB);
                    talking(net, ALICE, BOB);
                    run(net, alice, "idle()");
                    run(net, bob, "idle()");
                }),
                step("after the exchange computer reboots, settings and registrations are still there", () -> {
                    acme.computer().reboot();
                    until(net, () -> !net.engine.host(ACME).listening(5060));
                    until(net, () -> net.engine.host(ACME).listening(5060));
                    run(net, bob, "os.sleep(6) registered()");
                    run(net, dave, "assert(phone.dial('201@acme.craft'))");
                    answer(net, BOB);
                    talking(net, DAVE, BOB);
                    run(net, dave, "idle()");
                    run(net, bob, "idle()");
                }),
                step("the phone program on a 26x20 screen registers and dials from a contact", () -> {
                    pocket.computer().turnOn();
                    shows(net, pocket, "Phone 203@acme.craft");
                    shows(net, pocket, "Registered");
                    press(net, pocket, "c");
                    press(net, pocket, "a");
                    type(net, pocket, "bobby");
                    type(net, pocket, "201");
                    shows(net, pocket, ">bobby 201");
                    pocket.computer().queueEvent("key", new Object[] { ENTER, false });
                    shows(net, pocket, "Ringing bobby");
                    shows(net, pocket, "Your mic stays closed");
                    run(net, bob, "state('ringing_in') phone.hangup()");
                    shows(net, pocket, "Call ended: the call was");
                    run(net, bob, "idle()");
                }),
                step("an incoming call is shown, answered only by the game prompt, then ended", () -> {
                    run(net, bob, "assert(phone.dial('203'))");
                    shows(net, pocket, "INCOMING CALL");
                    shows(net, pocket, "prompt in the game.");
                    assertEquals(PhoneState.RINGING_IN, state(net, POCKET));
                    answer(net, POCKET);
                    // No certificate here: a contact's name is never shown for a caller nobody vouches for.
                    shows(net, pocket, "In call with Unverified:");
                    shows(net, pocket, "claims to be");
                    shows(net, pocket, "Mic open");
                    shows(net, pocket, "calls are silent");
                    press(net, pocket, "m");
                    shows(net, pocket, "Muted");
                    press(net, pocket, "x");
                    run(net, bob, "ended('hangup') idle()");
                    press(net, pocket, "h");
                    shows(net, pocket, "< Unverified:");
                    shows(net, pocket, "> bobby");
                    press(net, pocket, "b");
                }),
                step("the phone program shows the directory and leaves the phone on when closed", () -> {
                    press(net, pocket, "p");
                    shows(net, pocket, "600 Helpdesk");
                    press(net, pocket, "b");
                    press(net, pocket, "q");
                    until(net, () -> pocket.value("exited") != null);
                    shows(net, pocket, "Phone closed");
                    assertTrue(phones.status(POCKET).registered());
                }),
                step("the phone program on a 51x19 screen, and the exchange's call log", () -> {
                    run(net, alice, "local h = fs.open('/.trunkline/phone.cfg', 'w')"
                            + " h.write(textutils.serialise({contacts={}, history={}, settings={number='200',"
                            + " domain='acme.craft', account='alice', password='alice-pw'}})) h.close()");
                    run(net, alice, "os.queueEvent('char', 'q') assert(shell.run('phone'))");
                    // Switched off first, so that the command itself has to log in before it dials.
                    run(net, alice, "assert(shell.run('phone', 'off')) assert(not phone.state().registered)");
                    run(net, alice, "assert(shell.run('phone', 'dial', '201'))");
                    run(net, bob, "state('ringing_in') phone.hangup()");
                    run(net, alice, "ended('declined')");
                    press(net, acme, "c");
                    shows(net, acme, "200@acme.craft > 201");
                    press(net, acme, "p");
                    shows(net, acme, "201 " + west + "3");
                }));
        return cases.stream().onClose(net::close);
    }
}
