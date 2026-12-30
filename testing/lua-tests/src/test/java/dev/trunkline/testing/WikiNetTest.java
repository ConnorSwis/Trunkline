package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dan200.computercraft.core.computer.ComputerSide;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.core.service.CustomerBook;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The commands and programs of the wiki guides about networks, providers and phones, on the real engine. What each
 * command prints is written to the test log ({@code wiki output}), from where the pages quote it.
 */
class WikiNetTest {
    private int steps;

    /** The {@code lua} block of a wiki guide whose first line is {@code -- name}. */
    private static String block(String page, String name) throws IOException {
        var file = LuaWorld.modRom().resolve("../../../../../../../../wiki/guides/" + page + ".md").normalize();
        var found = Pattern.compile("(?ms)^```lua\\n(-- " + Pattern.quote(name) + ".*?)^```$")
                .matcher(Files.readString(file));
        assertTrue(found.find(), page + " has no block " + name);
        return found.group(1);
    }

    private void lua(NetworkWorld net, LuaNode node, String code) {
        var id = ++steps;
        node.computer().queueEvent("test_run", new Object[] { id, code });
        net.lua.runUntil(() -> node.value("result" + id) != null || node.failure() != null, Duration.ofSeconds(120));
        assertNull(node.failure());
        assertEquals("ok", node.value("result" + id), node.screen());
    }

    /** Runs {@code expression} on the node, prints what it gives and returns it. */
    private String show(NetworkWorld net, LuaNode node, String title, String expression) {
        var key = "o" + (steps + 1);
        lua(net, node, "harness.put('" + key + "', tostring(" + expression + "))");
        var out = (String) node.value(key);
        System.out.println("wiki output [" + title + "]\n" + out + "\nwiki output end");
        return out;
    }

    private static LuaNode start(NetworkWorld net, LuaNode node, String agent) {
        node.run(agent);
        node.computer().turnOn();
        net.lua.runUntil(() -> node.value("ready") != null || node.failure() != null, Duration.ofSeconds(60));
        assertNull(node.failure());
        return node;
    }

    private static String agent() throws IOException {
        return PureLuaTest.resource("support/drive.lua") + "\n" + PureLuaTest.resource("support/suite.lua")
                + "\n" + PureLuaTest.resource("support/tutorial/agent.lua");
    }

    private static void address(dev.trunkline.core.router.Router router, int side, String cidr) {
        var old = router.ports().get(side).config();
        router.setPort(side, new PortConfig(Cidr.parse(cidr), false, old.dhcp(), null, null, List.of(), true));
    }

    private static void reserve(NetworkWorld net, NodePos router, NodePos nic, String address) {
        net.engine.router(router).change(net.engine.deviceId(nic),
                new CustomerBook.Change().address(Ip4.parse(address)), CustomerBook.Options.NONE);
    }

    private static void house(NetworkWorld net, int z) {
        net.engine.put(NodeSpec.device(NetworkWorld.at(1, 0, z), NodeKind.ROUTER, Map.of("role", "home")));
        net.cable(NetworkWorld.at(2, 0, z));
    }

    /** The town of the network and provider pages: 10.0.0.x street, 10.0.1.x office, two houses. */
    @Test
    void townOfTheNetworkAndProviderPages() throws IOException {
        try (var net = new NetworkWorld(new NetLimits(), LuaWorld.exampleRom())) {
            var at = NetworkWorld.at(0, 0, 0);
            net.engine.put(NodeSpec.device(at, NodeKind.ROUTER, Map.of("role", "access")));
            for (var pos : new int[][] { { -1, -1 }, { 0, -1 }, { -2, -1 }, { 0, -2 }, { 0, -3 }, { 0, 1 }, { 0, 2 },
                    { 0, 3 }, { 0, 4 }, { 0, 5 }, { 0, 6 } }) {
                net.cable(NetworkWorld.at(pos[0], 0, pos[1]));
            }
            net.device(NetworkWorld.at(0, 0, -4), NodeKind.REGISTRY);
            var office = net.computer(1, NetworkWorld.at(-2, 0, 0));
            var router = net.engine.router(at);
            address(router, 3, "10.0.0.1/24");
            address(router, 2, "10.0.1.1/24");
            var shim = new WikiRouter(net.engine, at);
            office.setPeripheral(ComputerSide.RIGHT, shim);
            var agent = agent();
            start(net, office, agent);
            reserve(net, at, NetworkWorld.at(-2, 0, 0), "10.0.1.10");
            lua(net, office, "shell.run('ip', 'renew', 'eth0') addressed('10.0.1.10')");
            office.disk().makeDirectory("guide");
            LuaWorld.write(office.disk(), "accounts.lua", block("11-providers", "accounts.lua"));

            house(net, 3);
            var alex = start(net, net.computer(3, NetworkWorld.at(3, 0, 3)), agent);
            lua(net, alex, "addressed('192.168.1.') pings('10.0.1.10')");
            house(net, 6);
            var sam = start(net, net.computer(4, NetworkWorld.at(3, 0, 6)), agent);
            lua(net, sam, "addressed('192.168.1.') pings('10.0.1.10')");

            show(net, alex, "alex ip", "output('ip')");
            show(net, alex, "alex ping", "output('ping', '10.0.1.10')");
            show(net, alex, "alex traceroute", "output('traceroute', '10.0.1.10')");
            show(net, alex, "alex route", "output('route')");
            show(net, alex, "alex diagnose", "output('diagnose', '10.0.1.10')");
            show(net, office, "office ip", "output('ip')");
            show(net, office, "office netstat", "output('netstat')");

            // Names and errors.
            show(net, office, "domain register", "output('domain', 'register', 'town.craft')");
            show(net, office, "domain set", "output('domain', 'set', 'town.craft', '@', 'A', '10.0.1.10')");
            show(net, office, "domain records", "output('domain', 'records', 'town.craft')");
            show(net, alex, "nslookup", "output('nslookup', 'town.craft')");
            show(net, alex, "nslookup unknown", "output('nslookup', 'nothing.craft')");
            var connect = "(function() local n = require('trunkline.net') local c, code, message = n.connect('%s', %d, 4)"
                    + " if c then c:close() return 'connected' end return code .. ': ' .. message end)()";
            show(net, alex, "connect refused", connect.formatted("10.0.1.10", 80));
            show(net, alex, "connect unused address", connect.formatted("10.0.1.200", 80));
            show(net, alex, "connect no route", connect.formatted("10.99.0.1", 80));
            show(net, alex, "connect neighbour house", connect.formatted("10.0.0.11", 80));
            show(net, alex, "ip release", "output('ip', 'release', 'eth0') .. output('ip')");
            show(net, alex, "ip renew", "output('ip', 'renew', 'eth0') .. output('ip')");

            // A customer's life, as the office and the house see it.
            show(net, office, "accounts before allow", "output('accounts', 'new', 'alex', '10.0.0.10')");
            assertTrue(shim.asked(1));
            shim.allow(1);
            assertTrue(show(net, office, "accounts new", "output('accounts', 'new', 'alex', '10.0.0.10')")
                    .contains("alex added."));
            show(net, office, "accounts list open", "output('accounts', 'list')");
            lua(net, office, "assert(peripheral.find('trunkline_router').setRules({ open = false,"
                    + " portal = 'https://town.craft/', free = { '10.0.1.10' } }))");
            lua(net, alex, "eventually('10.0.1.1', true) sleep(3)");
            show(net, alex, "closed ping office router", "output('ping', '-c', '1', '10.0.1.1')");
            show(net, alex, "closed ping other house", "output('ping', '-c', '1', '10.0.0.11')");
            show(net, alex, "closed ip", "output('ip')");
            show(net, office, "accounts list closed", "output('accounts', 'list')");
            lua(net, office, "assert(shell.run('accounts', 'renew', 'alex', '30'))");
            var id = router.records().stream().filter(r -> r.name().equals("alex")).findFirst().orElseThrow().device();
            assertEquals("active", router.status(id).word());
            show(net, office, "accounts list active", "output('accounts', 'list')");
            // Data runs out. The office is no free address now, so that traffic to it is charged.
            lua(net, office, "assert(peripheral.find('trunkline_router').setRules({ open = false }))");
            lua(net, office, "local r = peripheral.find('trunkline_router') assert(r.setDevice('" + id
                    + "', { bytes = 200 }))");
            lua(net, alex, "sleep(6)");
            lua(net, alex, "for i = 1, 10 do net = require('trunkline.net') net.ping('10.0.1.10', 16, 1) end");
            show(net, office, "accounts list used up", "output('accounts', 'list')");
            assertEquals("used_up", router.status(id).word());
            show(net, alex, "used up ping", "output('ping', '-c', '1', '10.0.1.10')");
            show(net, alex, "used up ip", "output('ip')");
            lua(net, office, "local r = peripheral.find('trunkline_router') assert(r.setDevice('" + id
                    + "', { addBytes = 100000000 }, { requestId = 'order-17' }))");
            show(net, office, "accounts list again", "output('accounts', 'list')");
            show(net, alex, "served ip", "output('ip')");
            lua(net, office, "assert(peripheral.find('trunkline_router').setDevice('" + id + "', { blocked = true }))");
            lua(net, alex, "eventually('10.0.1.10', false)");
            show(net, alex, "blocked ping", "output('ping', '-c', '1', '10.0.1.10')");
            show(net, alex, "blocked ip", "output('ip')");
            show(net, office, "accounts list blocked", "output('accounts', 'list')");
            lua(net, office, "assert(peripheral.find('trunkline_router').setDevice('" + id + "', { blocked = false }))");
            lua(net, office, "assert(shell.run('accounts', 'stop', 'alex'))");
            show(net, office, "accounts list stopped", "output('accounts', 'list')");

            // The events of the watch program, as docs/api/event-list.lua shapes them.
            lua(net, office, "local w = window.create(term.current(), 1, 1, 60, 10, false) local old = term.redirect(w)"
                    + " parallel.waitForAny(function() shell.run('accounts', 'watch') end, function() sleep(0.5)"
                    + " os.queueEvent('trunkline_device', 'right', { action = 'ended', deviceId = 'x', name = 'alex' })"
                    + " sleep(0.5) end) term.redirect(old) local line = w.getLine(1) harness.put('watch', line)");
            assertEquals("ended\talex", ((String) office.value("watch")).strip());
            // Address blocks. A player placed the office's interface, so the registry knows whose it is.
            net.engine.put(NodeSpec.device(NetworkWorld.at(-2, 0, 0), NodeKind.NIC, Map.of("owner", "one")));
            lua(net, office, "sleep(3) addressed('10.0.1.')");
            show(net, office, "provider register", "(function() local p = require('trunkline.provider')"
                    + " local me, code, message = p.register('acme') return me and ('AS' .. me.asn .. ' credits '"
                    + " .. tostring(me.credits)) or (code .. ': ' .. message) end)()");
            show(net, office, "first block", "(function() local p = require('trunkline.provider')"
                    + " local r, code, message = p.requestPrefix('acme') return r and r.prefix or (code .. ': ' .. message) end)()");
            show(net, office, "second block", "(function() local p = require('trunkline.provider')"
                    + " local r, code, message = p.requestPrefix('acme') return r and r.prefix or (code .. ': ' .. message) end)()");

        }
    }

    /** Two providers, each with a border router, on one cable between them. */
    @Test
    void twoProvidersOfTheProviderPage() throws IOException {
        try (var net = new NetworkWorld(new NetLimits())) {
            var mine = NetworkWorld.at(0, 0, 0);
            var theirs = NetworkWorld.at(3, 0, 0);
            net.engine.put(NodeSpec.device(mine, NodeKind.ROUTER, Map.of("role", "border", "owner", "one")));
            net.engine.put(NodeSpec.device(theirs, NodeKind.ROUTER, Map.of("role", "border", "owner", "two")));
            net.cable(NetworkWorld.at(1, 0, 0));
            net.cable(NetworkWorld.at(2, 0, 0));
            net.cable(NetworkWorld.at(-1, 0, 0));
            net.cable(NetworkWorld.at(4, 0, 0));
            address(net.engine.router(mine), 4, "10.0.0.1/24");
            address(net.engine.router(theirs), 5, "10.50.0.1/24");
            var agent = agent();
            var here = start(net, net.computer(1, NetworkWorld.at(-2, 0, 0)), agent);
            var there = start(net, net.computer(2, NetworkWorld.at(5, 0, 0)), agent);
            lua(net, here, "addressed('10.0.0.') sleep(2)");
            lua(net, there, "addressed('10.50.0.') sleep(2)");
            var other = show(net, there, "their address", "require('trunkline.net').localAddress()");
            show(net, here, "before trust", "output('ping', '-c', '1', '" + other + "')");
            net.engine.router(mine).trust(net.engine.deviceId(theirs), true);
            lua(net, here, "sleep(3)");
            show(net, here, "one side trusts", "output('ping', '-c', '1', '" + other + "')");
            net.engine.router(theirs).trust(net.engine.deviceId(mine), true);
            lua(net, here, "sleep(3)");
            show(net, here, "both trust", "output('ping', '-c', '1', '" + other + "')");
            show(net, here, "both trust trace", "output('traceroute', '" + other + "')");
        }
    }

    /** The exchange of the calls and phone pages: sign-up, a hook, texts, calls and pbxd's commands. */
    @Test
    void exchangeOfThePhonePages() throws IOException {
        try (var net = new NetworkWorld(new NetLimits(), LuaWorld.exampleRom())) {
            var at = NetworkWorld.at(0, 0, 0);
            net.engine.put(NodeSpec.device(at, NodeKind.ROUTER, Map.of("role", "home")));
            for (var x = 1; x <= 4; x++) net.cable(NetworkWorld.at(-x, 0, 0));
            net.cable(NetworkWorld.at(1, 0, 0));
            net.cable(NetworkWorld.at(2, 0, 0));
            net.device(NetworkWorld.at(3, 0, 0), NodeKind.REGISTRY);
            var exchange = net.computer(1, NetworkWorld.at(-1, 0, 1));
            var alex = net.computer(2, NetworkWorld.at(-2, 0, 1));
            var sam = net.computer(3, NetworkWorld.at(-3, 0, 1));
            var north = net.computer(4, NetworkWorld.at(-4, 0, 1));
            var nora = net.computer(5, NetworkWorld.at(-4, 0, -1));
            var agent = agent();
            start(net, exchange, agent);
            start(net, north, agent);
            var here = show(net, exchange, "exchange address",
                    "(function() addressed('192.168.') return require('trunkline.net').localAddress() end)()");
            var there = show(net, north, "north address",
                    "(function() addressed('192.168.') return require('trunkline.net').localAddress() end)()");
            exchange.disk().makeDirectory("srv/pbxd");
            LuaWorld.write(exchange.disk(), "srv/pbxd/hook.lua", block("21-phone-company", "hook.lua"));

            show(net, exchange, "domain register", "output('domain', 'register', 'acme.craft')");
            show(net, exchange, "domain set",
                    "output('domain', 'set', 'acme.craft', 'phone', 'A', '" + here + "')");
            var init = "(function() fs.makeDir('/pkg') fs.copy('/rom/examples/exchange', '/pkg/exchange')"
                    + " return drive({ '/pkg/exchange/pbxd.lua', 'init', '%s' }, function(screen)"
                    + " screen.answer('Allow sign-up?', '') screen.answer('First number', '')"
                    + " screen.answer('Last number', '') screen.answer('Numbers per computer', '')"
                    + " screen.answer('Show callers as verified?', '') screen.waitFor('Sign-up open') end) end)()";
            show(net, exchange, "pbxd init", init.formatted("phone.acme.craft"));
            show(net, exchange, "service enable",
                    "output('service', 'enable', 'pbxd', '/pkg/exchange/pbxd.lua')");
            lua(net, exchange, "running('pbxd')");
            show(net, exchange, "service status", "output('service', 'status')");

            show(net, north, "north register", "output('domain', 'register', 'north.craft')");
            show(net, north, "north set", "output('domain', 'set', 'north.craft', 'phone', 'A', '" + there + "')");
            show(net, north, "north init", init.formatted("phone.north.craft"));
            show(net, north, "north enable", "output('service', 'enable', 'pbxd', '/pkg/exchange/pbxd.lua')");
            lua(net, north, "running('pbxd')");
            show(net, exchange, "acme cert", "output('/pkg/exchange/pbxd.lua', 'cert')");
            show(net, north, "north cert", "output('/pkg/exchange/pbxd.lua', 'cert')");
            lua(net, exchange, "sleep(3)");

            var client = PureLuaTest.resource("support/textclient.lua");
            alex.run("EXCHANGE = '" + here + "'\n" + client);
            sam.run("EXCHANGE = '" + here + "'\n" + client);
            alex.computer().turnOn();
            sam.computer().turnOn();
            net.lua.runUntil(() -> alex.value("agent") != null && sam.value("agent") != null, Duration.ofSeconds(30));
            var report = "local r = %s harness.put('%s', textutils.serialise(r, { compact = true }))";
            run(net, alex, report.formatted("signup('alex-pw')", "alexnumber"), "alex signup");
            run(net, sam, report.formatted("signup('sam-pw')", "samnumber"), "sam signup");
            run(net, sam, report.formatted("signup('third-pw')", "third"), "a second number for one computer");
            run(net, sam, report.formatted("signup('fourth-pw')", "fourth"), "a third number for one computer");
            run(net, alex, report.formatted("register('1000', 'phone.acme.craft', '1000', 'alex-pw')", "reg"),
                    "register");
            run(net, alex, report.formatted("text('1000@phone.acme.craft', '1001', 'hello')", "stored"),
                    "text to a phone which is away");
            run(net, alex, report.formatted("rpc({ v = 1, m = 'INVITE', call = id(), seq = 1,"
                    + " from = '1000@phone.acme.craft', to = '1001' }, 6)", "away"), "call to a phone which is away");
            run(net, sam, report.formatted("register('1001', 'phone.acme.craft', '1001', 'sam-pw')", "reg"),
                    "register sam");
            run(net, sam, report.formatted("expect()", "got"), "the text arrives");
            run(net, alex, report.formatted("rpc({ v = 1, m = 'INVITE', call = id(), seq = 1,"
                    + " from = '1000@phone.acme.craft', to = '1001' }, 6)", "invite"), "call answered by the exchange");
            run(net, alex, report.formatted("rpc({ v = 1, m = 'INVITE', call = id(), seq = 1,"
                    + " from = '1000@phone.acme.craft', to = '1999' }, 6)", "unknown"), "call to an unknown number");
            run(net, sam, report.formatted("register('1002', 'phone.acme.craft', '1002', 'third-pw')", "reg"),
                    "register the barred number");
            run(net, sam, report.formatted("rpc({ v = 1, m = 'INVITE', call = id(), seq = 1,"
                    + " from = '1002@phone.acme.craft', to = '1000' }, 6)", "barred"), "the hook refuses a call");
            run(net, sam, report.formatted("text('1002@phone.acme.craft', '1000', 'hi')", "barredtext"),
                    "the hook refuses a text");
            run(net, alex, report.formatted("text('1000@phone.acme.craft', '1000@phone.north.craft', 'hi north')",
                    "far"), "a text to the other company");

            nora.run("EXCHANGE = '" + there + "'\n" + client);
            nora.computer().turnOn();
            net.lua.runUntil(() -> nora.value("agent") != null, Duration.ofSeconds(30));
            run(net, nora, report.formatted("signup('nora-pw')", "noranumber"), "nora signs up at north");
            run(net, nora, report.formatted("register('1000', 'phone.north.craft', '1000', 'nora-pw')", "reg"),
                    "nora registers");
            run(net, alex, report.formatted("text('1000@phone.acme.craft', '1000@phone.north.craft', 'hi again')",
                    "far2"), "a second text to the other company");
            run(net, nora, report.formatted("expect()", "got"), "nora gets it");
            run(net, alex, report.formatted("rpc({ v = 1, m = 'INVITE', call = id(), seq = 1,"
                    + " from = '1000@phone.acme.craft', to = '1000@phone.north.craft' }, 10)", "farcall"),
                    "a call to the other company");
            var pbxd = "output('/pkg/exchange/pbxd.lua'%s)";
            show(net, exchange, "used by the hook", "(function() sleep(2) local h = fs.open('/srv/pbxd/used.txt', 'r')"
                    + " local t = h.readAll() h.close() return t end)()");
            for (var words : new String[][] { { "signups" }, { "messages" }, { "counts" }, { "queue", "800", "Desk",
                    "1000", "1001" }, { "menu", "500", "text", "Acme.", "1", "shop" }, { "menu", "500", "1", "1000",
                    "Shop" }, { "suspend", "1001" }, { "resume", "1001" }, { "replace", "1001" }, { "code", "1005" },
                    { "remove", "1002" }, { "signup", "off" }, { "signup" }, { "forwards", "deny" }, { "--help" } }) {
                var arguments = new StringBuilder();
                for (var word : words) arguments.append(", '").append(word).append("'");
                show(net, exchange, "pbxd " + String.join(" ", words), pbxd.formatted(arguments));
            }
            lua(net, exchange, "sleep(3)");
            run(net, sam, report.formatted("signup('late-pw')", "closed"), "sign-up when closed");
            show(net, exchange, "service logs", "output('service', 'logs', 'pbxd')");
            show(net, exchange, "service stop", "output('service', 'stop', 'pbxd')");
            run(net, alex, "local ok, why = pcall(register, '1000', 'phone.acme.craft', '1000', 'alex-pw')"
                    + " harness.put('down', ok and 'answered' or tostring(why))", "the exchange is stopped");
        }
    }

    /** As {@link #lua}, for a scripted telephone, printing every value the chunk put. */
    private void run(NetworkWorld net, LuaNode node, String code, String title) {
        var before = new java.util.HashSet<>(node.values().keySet());
        var id = ++steps;
        node.computer().queueEvent("test_run", new Object[] { id, code });
        net.lua.runUntil(() -> node.value("result" + id) != null, Duration.ofSeconds(80));
        var out = new ArrayList<String>();
        node.values().forEach((key, value) -> {
            if (!before.contains(key) && !key.startsWith("result")) out.add(String.valueOf(value));
        });
        System.out.println("wiki output [" + title + "]\n" + node.value("result" + id) + " " + out + "\nwiki output end");
    }
}
