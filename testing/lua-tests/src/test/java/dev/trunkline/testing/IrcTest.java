package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.luabridge.TrunklineLuaApi;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;

/**
 * The chat server and client on real computers and the real engine: two networks joined by a router, a name
 * server publishing the SRV record, the shipped {@code ircd}, scripted users of {@code chatd.irc} and the
 * {@code irc} program of examples/chat driven by key events.
 */
class IrcTest {
    private static final int WEST = 4;
    private static final int EAST = 5;
    private static final int ENTER = 257;

    private int steps;

    /** Runs a chunk on an agent computer and fails unless it completes without an error. */
    private void run(NetworkWorld net, LuaNode node, String code) {
        var id = ++steps;
        node.computer().queueEvent("test_run", new Object[] { id, code });
        net.lua.runUntil(() -> node.value("result" + id) != null, Duration.ofSeconds(90));
        assertNull(node.value("crash"));
        assertEquals("ok", node.value("result" + id), node.screen());
    }

    private static void until(NetworkWorld net, java.util.function.BooleanSupplier done) {
        net.lua.runUntil(done, Duration.ofSeconds(60));
    }

    private static String lines(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    private static DynamicNode step(String name, Executable body) {
        return dynamicTest(name, body);
    }

    private static void type(NetworkWorld net, LuaNode node, String text) {
        node.computer().queueEvent("paste", new Object[] { text });
        node.computer().queueEvent("key", new Object[] { ENTER, false });
        net.lua.step();
    }

    private static String screen(LuaNode node) {
        var window = node.value("screen");
        if (System.getenv("DUMP") != null) System.out.println("---\n" + (window != null ? window : node.screen()));
        return window != null ? (String) window : node.screen();
    }

    private static void shows(NetworkWorld net, LuaNode node, String text) {
        try {
            until(net, () -> screen(node).contains(text));
        } catch (AssertionError e) {
            throw new AssertionError("Screen never showed '" + text + "':\n" + screen(node), e);
        }
    }

    @TestFactory
    Stream<DynamicNode> protocolAndServerCore() {
        List<DynamicNode> cases = new ArrayList<>();
        try (var world = new LuaWorld(LuaWorld.exampleRom())) {
            var node = world.computer(1).addApi(new TrunklineLuaApi())
                    .run(PureLuaTest.resource("support/suite.lua") + "\n" + PureLuaTest.resource("suites/irc.lua"));
            world.runPrograms(Duration.ofSeconds(120));
            for (var i = 1; node.value("case%03d".formatted(i)) != null; i++) {
                var failure = node.value("fail%03d".formatted(i));
                cases.add(dynamicTest((String) node.value("case%03d".formatted(i)), () -> assertNull(failure)));
            }
        }
        assertFalse(cases.isEmpty(), "no cases ran");
        return cases.stream();
    }

    @TestFactory
    Stream<DynamicNode> chatAcrossTwoNetworks() {
        var net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom());
        var router = NetworkWorld.at(0, 0, 0);
        net.device(router, NodeKind.ROUTER);
        for (var x = 1; x <= 5; x++) {
            net.cable(NetworkWorld.at(-x, 0, 0));
            net.cable(NetworkWorld.at(x, 0, 0));
        }
        // Alice is at the far end of the west run, so that cutting one cable isolates only her.
        NodePos alicesCable = NetworkWorld.at(-4, 0, 0);
        var alice = net.computer(1, NetworkWorld.at(-5, 0, 1));
        var eve = net.computer(2, NetworkWorld.at(-2, 0, 1));
        var bob = net.computer(3, NetworkWorld.at(2, 0, 1));
        var server = net.computer(4, NetworkWorld.at(3, 0, -1));
        var names = net.computer(5, NetworkWorld.at(4, 0, 1));
        var carol = net.computer(6, NetworkWorld.at(-3, 0, -1));
        var dave = net.computer(7, NetworkWorld.at(5, 0, -1));

        var ports = net.engine.router(router).ports();
        var westGateway = ports.get(WEST).config().address().address().toString();
        var eastGateway = ports.get(EAST).config().address().address().toString();
        var west = westGateway.substring(0, westGateway.lastIndexOf('.') + 1);
        var east = eastGateway.substring(0, eastGateway.lastIndexOf('.') + 1);
        var serverAddress = east + "3";
        var namesAddress = east + "4";

        java.util.function.BiFunction<String, String, String> configure = (address, gateway) ->
                "assert(trunkline.configure('eth0', {mode='static', address='%s/24', gateway='%s', dns={'%s'}}))\n"
                        .formatted(address, gateway, namesAddress);

        names.run(configure.apply(namesAddress, eastGateway) + lines(
                "local h = fs.open('/etc/dnsd.cfg', 'w')",
                "h.write(textutils.serialise({recursive=false, zones={['corp.net']={",
                "  {name='chat', type='A', value='" + serverAddress + "'},",
                "  {name='_irc._stream', type='SRV', value='chat', port=6697}}}}))",
                "h.close()",
                "shell.run('dnsd')"));
        server.run(configure.apply(serverAddress, eastGateway) + lines(
                "if not fs.exists('/etc/ircd.cfg') then",
                "  local auth = require('trunkline.auth')",
                "  local h = fs.open('/etc/ircd.cfg', 'w')",
                "  h.write(textutils.serialise({name='irc.corp.net', port=6697, motd='Be kind.\\nNo griefing.',",
                "    pingInterval=2, pingTimeout=6, opers={root=assert(auth.register('toor-pw', 1000))}}))",
                "  h.close()",
                "end",
                "local runs = 0",
                "while true do",
                "  shell.run('ircd')",
                "  runs = runs + 1",
                "  harness.put('stopped', runs)",
                "  os.pullEvent('test_restart')",
                "end"));
        var agent = PureLuaTest.resource("support/ircagent.lua");
        alice.run(configure.apply(west + "2", westGateway) + agent);
        eve.run(configure.apply(west + "3", westGateway) + agent);
        bob.run(configure.apply(east + "2", eastGateway) + agent);
        carol.run(configure.apply(west + "4", westGateway)
                + "shell.run('irc', 'corp.net', 'carol')\nharness.put('exited', true)\nos.pullEvent('never')\n");
        // The same program on a pocket computer's screen size.
        dave.run(configure.apply(east + "5", eastGateway) + lines(
                "local window_ = window.create(term.current(), 1, 1, 26, 20)",
                "local native = term.redirect(window_)",
                "parallel.waitForAll(function()",
                "  shell.run('irc', 'corp.net', 'dave')",
                "  harness.put('exited', true)",
                "end, function()",
                "  while true do",
                "    local rows = {}",
                "    for y = 1, 20 do rows[y] = window_.getLine(y) end",
                "    harness.put('screen', table.concat(rows, '\\n'))",
                "    os.sleep(0.1)",
                "  end",
                "end)"));

        List<DynamicNode> cases = List.of(
                step("two users on different networks find the server by its SRV record", () -> {
                    names.computer().turnOn();
                    until(net, () -> net.engine.host(5).listening(53));
                    server.computer().turnOn();
                    until(net, () -> net.engine.host(4).listening(6697));
                    for (var node : List.of(alice, bob, eve)) node.computer().turnOn();
                    until(net, () -> alice.value("agent") != null && bob.value("agent") != null && eve.value("agent") != null);
                    run(net, alice, "a = start{server='corp.net', nick='alice'}; expect(a, 'ready')"
                            + " assert(a.serverName == 'irc.corp.net' and a.boundPort == 6697)");
                    run(net, bob, "b = start{server='corp.net', nick='bob'}; expect(b, 'ready')");
                }),
                step("the message of the day is shown", () ->
                        run(net, alice, "a:sendCommand('MOTD') local found"
                                + " expect(a, 'numeric', function(e) return e.text:find('No griefing') ~= nil end)")),
                step("join, names and channel messages in both directions", () -> {
                    run(net, alice, "a:join('#den') expect(a, 'namesEnd') assert(a.channels['#den'].members.alice.op)");
                    run(net, bob, "b:join('#den') expect(b, 'namesEnd') local m = b.channels['#den'].members"
                            + " assert(m.alice.op and m.bob and not m.bob.op)");
                    run(net, alice, "expect(a, 'join', function(e) return e.nick == 'bob' end) assert(a:say('#den', 'hello bob'))");
                    run(net, bob, "local e = said(b, 'hello bob') assert(e.nick == 'alice' and e.buffer == '#den')"
                            + " assert(b:say('#den', 'hi alice \\226\\130\\172'))");
                    run(net, alice, "said(a, 'hi alice \\226\\130\\172')");
                }),
                step("a long message arrives in order in pieces", () -> {
                    run(net, alice, "assert(a:say('#den', ('a'):rep(380) .. ('b'):rep(100)))");
                    run(net, bob, "said(b, ('a'):rep(380)) said(b, ('b'):rep(100))");
                }),
                step("direct messages, actions, away and whois", () -> {
                    run(net, bob, "b:sendCommand('AWAY', nil, 'digging') numeric(b, '306')");
                    run(net, alice, "assert(a:say('bob', 'psst')) local e = numeric(a, '301') assert(e.text:find('digging'))");
                    run(net, bob, "local e = said(b, 'psst') assert(e.private and e.buffer == 'alice')"
                            + " b:sendCommand('AWAY') numeric(b, '305') assert(b:action('alice', 'waves'))");
                    run(net, alice, "assert(said(a, 'waves').action) a:sendCommand('WHOIS', {'bob'})"
                            + " assert(numeric(a, '319').text:find('#den')) numeric(a, '318')");
                    run(net, alice, "a:say('nobody', 'x') numeric(a, '401')");
                }),
                step("accounts: register, then a wrong password is refused", () -> {
                    run(net, alice, "assert(a:registerAccount('correct horse')) expect(a, 'login') assert(a.loggedIn == 'alice')");
                    run(net, eve, "e = start{server='corp.net', nick='alice', password='wrong horse'}"
                            + " local f = expect(e, 'failed') assert(f.code == 'denied', f.code)"
                            + " assert(e.state == 'disconnected' and not e.sid)");
                }),
                step("a registered nick cannot be stolen", () -> {
                    run(net, eve, "e = start{server='corp.net', nick='alice'} expect(e, 'ready')"
                            + " assert(e.nick == 'alice_', e.nick)"
                            + " e:sendCommand('NICK', {'ALICE'}) expect(e, 'error', function(x) return x.numeric == '433' end)"
                            + " e:sendCommand('NICK', {'bob'}) expect(e, 'error', function(x) return x.numeric == '433' end)"
                            + " e:sendCommand('NICK', {'eve'}) expect(e, 'nick') assert(e.nick == 'eve')");
                }),
                step("channel modes: topic lock, moderation and voice", () -> {
                    run(net, alice, "mark(a)");
                    run(net, bob, "mark(b) b:sendCommand('TOPIC', {'#den'}, 'bob was here') numeric(b, '482')"
                            + " b:sendCommand('MODE', {'#den', '+m'}) numeric(b, '482')");
                    run(net, alice, "a:sendCommand('TOPIC', {'#den'}, 'Official topic') expect(a, 'topic')"
                            + " a:sendCommand('MODE', {'#den', '+m'}) expect(a, 'mode')");
                    run(net, bob, "expect(b, 'mode') assert(b.channels['#den'].topic == 'Official topic')"
                            + " b:say('#den', 'muted?') numeric(b, '404')");
                    run(net, alice, "a:sendCommand('MODE', {'#den', '+v', 'bob'}) expect(a, 'mode')"
                            + " assert(a.channels['#den'].members.bob.voice)");
                    run(net, bob, "expect(b, 'mode') assert(b:say('#den', 'voiced'))");
                    run(net, alice, "said(a, 'voiced')"
                            + " for _, e in ipairs(a.events) do assert(e.text ~= 'muted?') end"
                            + " a:sendCommand('MODE', {'#den', '-mv', 'bob'}) expect(a, 'mode')"
                            + " a:sendCommand('MODE', {'#den', '+o', 'bob'}) expect(a, 'mode')"
                            + " a:sendCommand('MODE', {'#den', '-o', 'bob'}) expect(a, 'mode')");
                }),
                step("outsiders cannot speak into the channel", () ->
                        run(net, eve, "mark(e) e:say('#den', 'spam') numeric(e, '404')")),
                step("kick removes a user, who is not rejoined automatically", () -> {
                    run(net, eve, "mark(e) e:join('#den') expect(e, 'namesEnd') e:sendCommand('KICK', {'#den', 'bob'})"
                            + " numeric(e, '482')");
                    run(net, alice, "mark(a) a:sendCommand('KICK', {'#den', 'eve'}, 'calm down') expect(a, 'kick')");
                    run(net, eve, "local k = expect(e, 'kick') assert(k.me and k.text == 'calm down')"
                            + " assert(not e.channels['#den'] and not e.wanted['#den'])");
                }),
                step("bans keep a user out until lifted", () -> {
                    run(net, alice, "a:sendCommand('MODE', {'#den', '+b', 'eve'}) expect(a, 'mode')"
                            + " a:sendCommand('MODE', {'#den', 'b'}) assert(numeric(a, '367').text:find('eve!%*@%*'))");
                    run(net, eve, "mark(e) e:join('#den') numeric(e, '474')");
                    run(net, alice, "a:sendCommand('MODE', {'#den', '-b', 'eve'}) expect(a, 'mode')"
                            + " a:sendCommand('MODE', {'#den', '+b', '*!*@" + west + "3'}) expect(a, 'mode')");
                    run(net, eve, "mark(e) e:join('#den') numeric(e, '474')");
                    run(net, alice, "a:sendCommand('MODE', {'#den', '-b', '*!*@" + west + "3'}) expect(a, 'mode')");
                    run(net, eve, "mark(e) e:join('#den') expect(e, 'namesEnd') e:part('#den') expect(e, 'part')");
                }),
                step("keyed, limited, invite-only and private channels", () -> {
                    run(net, alice, "mark(a) a:join('#vault') expect(a, 'namesEnd')"
                            + " a:sendCommand('MODE', {'#vault', '+k', 'sesame'}) expect(a, 'mode')");
                    run(net, eve, "mark(e) e:join('#vault') numeric(e, '475') e:join('#vault', 'guess') numeric(e, '475')"
                            + " e:join('#vault', 'sesame') expect(e, 'namesEnd') e:part('#vault') expect(e, 'part')");
                    run(net, alice, "a:sendCommand('MODE', {'#vault', '-k+l', 'sesame', '1'}) expect(a, 'mode')");
                    run(net, eve, "mark(e) e:join('#vault') numeric(e, '471')");
                    run(net, alice, "a:sendCommand('MODE', {'#vault', '-l+is'}) expect(a, 'mode')");
                    run(net, eve, "mark(e) e:join('#vault') numeric(e, '473') e:sendCommand('LIST') numeric(e, '323')"
                            + " for _, x in ipairs(e.events) do assert(not tostring(x.text):find('#vault') or x.numeric ~= '322') end"
                            + " e:sendCommand('WHOIS', {'alice'}) assert(not numeric(e, '319').text:find('#vault'))");
                    run(net, alice, "a:sendCommand('INVITE', {'eve', '#vault'}) numeric(a, '341')");
                    run(net, eve, "local i = expect(e, 'invite') assert(i.channel == '#vault' and i.nick == 'alice')"
                            + " e:join('#vault') expect(e, 'namesEnd') e:part('#vault') expect(e, 'part')");
                }),
                step("a server operator can moderate anywhere", () -> {
                    run(net, bob, "mark(b) b:sendCommand('OPER', {'root'}, 'nope')"
                            + " expect(b, 'error', function(x) return x.text:find('Wrong operator') ~= nil end)"
                            + " b:sendCommand('OPER', {'root'}, 'toor-pw') numeric(b, '381')");
                    run(net, eve, "mark(e)");
                    run(net, bob, "b:sendCommand('KILL', {'eve'}, 'enough')");
                    run(net, eve, "expect(e, 'note', function(x) return x.text:find('Killed by bob') ~= nil end)"
                            + " expect(e, 'disconnected') e:quit()");
                }),
                step("a flood disconnects only the flooder", () -> {
                    run(net, eve, "local c = dial('" + serverAddress + "', 6697)"
                            + " c:send('NICK flood\\r\\nUSER f 0 * :f\\r\\n') assert(lineWith(c, ' 001 '))"
                            + " c:send(('PRIVMSG alice :x\\r\\n'):rep(200))"
                            + " assert(lineWith(c, 'Excess flood', 20)) c:close()");
                    run(net, alice, "mark(a) assert(a.state == 'ready')");
                    run(net, bob, "assert(b:say('#den', 'still here'))");
                    run(net, alice, "said(a, 'still here')");
                }),
                step("malformed lines are answered or ignored and the server survives", () -> {
                    run(net, eve, "local c = dial('" + serverAddress + "', 6697)"
                            + " local junk = {} for i = 0, 255 do junk[#junk + 1] = string.char(i) end"
                            + " c:send(table.concat(junk) .. '\\r\\n' .. ':\\r\\n::::\\r\\nNICK\\r\\nNICK 9bad\\r\\n')"
                            + " assert(lineWith(c, ' 431 ')) assert(lineWith(c, ' 432 '))"
                            + " c:send(('z'):rep(3000) .. '\\r\\nJOIN #den\\r\\n')"
                            + " assert(lineWith(c, ' 417 ')) assert(lineWith(c, ' 451 '))"
                            + " c:send('NICK junk\\r\\nUSER j 0 * :j\\r\\nBOGUS\\r\\nMODE\\r\\nPING alive\\r\\n')"
                            + " assert(lineWith(c, ' 421 ')) assert(lineWith(c, ' 461 ')) assert(lineWith(c, 'alive'))"
                            + " c:send('QUIT\\r\\n') assert(lineWith(c, 'ERROR')) c:close()");
                }),
                step("connections from one address are limited", () ->
                        run(net, eve, "local open = {} for i = 1, 4 do open[i] = dial('" + serverAddress + "', 6697)"
                                + " open[i]:send('PING ' .. i .. '\\r\\n') assert(lineWith(open[i], 'PONG')) end"
                                + " local extra = dial('" + serverAddress + "', 6697)"
                                + " assert(lineWith(extra, 'Too many connections')) extra:close()"
                                + " for i = 1, 4 do open[i]:close() end")),
                step("a silent client times out", () ->
                        run(net, eve, "local c = dial('" + serverAddress + "', 6697)"
                                + " c:send('NICK quiet\\r\\nUSER q 0 * :q\\r\\n') assert(lineWith(c, ' 001 '))"
                                + " assert(lineWith(c, 'PING', 10)) assert(lineWith(c, 'Ping timeout', 15)) c:close()")),
                step("the irc program: join, talk, tabs and nick list on a 51x19 screen", () -> {
                    carol.computer().turnOn();
                    shows(net, carol, "Connected as carol");
                    type(net, carol, "/join #den");
                    shows(net, carol, "carol joined #den");
                    shows(net, carol, "@alice");
                    shows(net, carol, "Official topic");
                    type(net, carol, "hello from the program");
                    run(net, alice, "said(a, 'hello from the program')");
                    run(net, bob, "assert(b:say('#den', 'welcome carol'))");
                    shows(net, carol, "<bob> welcome carol");
                    type(net, carol, "/nosuch");
                    shows(net, carol, "Unknown command /nosuch");
                }),
                step("the irc program on a 26x20 screen, with a password that is not shown", () -> {
                    dave.computer().turnOn();
                    shows(net, dave, "Connected as dave");
                    type(net, dave, "/join #den");
                    shows(net, dave, "dave joined #den");
                    type(net, dave, "small screen here");
                    shows(net, carol, "<dave> small screen here");
                    shows(net, dave, "<dave> small screen");
                    dave.computer().queueEvent("paste", new Object[] { "/register hunter22" });
                    shows(net, dave, "/register ********");
                    assertFalse(screen(dave).contains("hunter22"), screen(dave));
                    dave.computer().queueEvent("key", new Object[] { ENTER, false });
                    shows(net, dave, "registered");
                    type(net, dave, "/server save home");
                    shows(net, dave, "irc home");
                    type(net, dave, "/quit bye");
                    until(net, () -> dave.value("exited") != null);
                    shows(net, carol, "dave quit");
                }),
                step("a registered channel and the accounts survive a server restart; clients rejoin", () -> {
                    run(net, alice, "mark(a) a:sendCommand('CHANNEL', {'REGISTER', '#den'})"
                            + " expect(a, 'notice', function(x) return x.text:find('registered') ~= nil end)"
                            + " a:sendCommand('MODE', {'#den', '+b', 'mallory'}) expect(a, 'mode') mark(a)");
                    run(net, bob, "mark(b)");
                    server.computer().queueEvent("terminate", null);
                    until(net, () -> server.value("stopped") != null);
                    run(net, alice, "expect(a, 'note', function(x) return x.text:find('shutting down') ~= nil end)"
                            + " expect(a, 'disconnected') expect(a, 'waiting')");
                    run(net, bob, "expect(b, 'disconnected') assert(not b:say('#den', 'lost'))");
                    server.computer().queueEvent("test_restart", null);
                    until(net, () -> net.engine.host(4).listening(6697));
                    run(net, alice, "expect(a, 'ready', nil, 40) expect(a, 'namesEnd', function(x) return x.buffer == '#den' end)"
                            + " assert(a.loggedIn == 'alice' and a.nick == 'alice', 'not logged in again')"
                            + " assert(a.channels['#den'].topic == 'Official topic', 'topic lost')"
                            + " assert(a.channels['#den'].members.alice.op, 'founder has no op')"
                            + " a:sendCommand('MODE', {'#den', 'b'}) assert(numeric(a, '367').text:find('mallory'))");
                    run(net, bob, "expect(b, 'ready', nil, 40) expect(b, 'namesEnd', function(x) return x.buffer == '#den' end)"
                            + " assert(not b.channels['#den'].members.bob.op)");
                    run(net, bob, "assert(b:say('#den', 'after the restart'))");
                    shows(net, carol, "<bob> after the restart");
                }),
                step("a cut cable is noticed, and the client returns with its nick and channels", () -> {
                    run(net, alice, "mark(a)");
                    run(net, bob, "mark(b)");
                    net.engine.remove(alicesCable);
                    run(net, alice, "local d = expect(a, 'disconnected', nil, 30) expect(a, 'waiting')");
                    run(net, bob, "local q = expect(b, 'quit', function(x) return x.nick == 'alice' end, 30)"
                            + " assert(q.text == 'Ping timeout', q.text)");
                    net.cable(alicesCable);
                    run(net, alice, "expect(a, 'ready', nil, 60) expect(a, 'namesEnd', function(x) return x.buffer == '#den' end)"
                            + " assert(a.nick == 'alice' and a.channels['#den'].members.alice.op)");
                    run(net, bob, "expect(b, 'join', function(x) return x.nick == 'alice' end, 30) assert(b:say('#den', 'welcome back'))");
                    run(net, alice, "said(a, 'welcome back')");
                }),
                step("after the server computer reboots without warning, data is intact", () -> {
                    run(net, alice, "mark(a)");
                    server.computer().reboot();
                    run(net, alice, "expect(a, 'disconnected', nil, 40) expect(a, 'ready', nil, 60)"
                            + " expect(a, 'namesEnd', function(x) return x.buffer == '#den' end)"
                            + " assert(a.loggedIn == 'alice' and a.channels['#den'].topic == 'Official topic')");
                }),
                step("quitting ends the client for good", () -> {
                    run(net, alice, "mark(a) a:quit('done') expect(a, 'stopped') assert(a.state == 'disconnected' and not a.sid)");
                    type(net, carol, "/quit");
                    until(net, () -> carol.value("exited") != null);
                }));
        return cases.stream().onClose(net::close);
    }
}
