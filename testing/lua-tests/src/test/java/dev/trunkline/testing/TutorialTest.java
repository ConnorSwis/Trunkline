package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dan200.computercraft.api.peripheral.IPeripheral;
import dan200.computercraft.core.computer.ComputerSide;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.core.service.CustomerBook;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/**
 * The locker website example, the rough edges of a lone home router, and the programs of the wiki's provider and
 * phone company pages.
 */
class TutorialTest {
    private static Path guide(String name) {
        return LuaWorld.modRom().resolve("../../../../../../../../wiki/guides/" + name + ".md").normalize();
    }

    /**
     * The tagged blocks of a page: {@code <!-- program: name path -->} and {@code <!-- command: name -->} by name,
     * {@code <!-- file: computer path -->} by path.
     */
    private static Map<String, String> blocks(Path page) throws IOException {
        var block = Pattern.compile("(?ms)^<!-- (program|command|file): (\\S+)(?: (\\S+))? -->\\n```\\w*\\n(.*?)^```$")
                .matcher(Files.readString(page));
        Map<String, String> blocks = new LinkedHashMap<>();
        while (block.find()) {
            var name = block.group(1).equals("file") ? block.group(3) : block.group(2);
            blocks.put(name, block.group(4));
        }
        return blocks;
    }

    /** The website of examples/locker, set up as its README says, against a locker's book on the real port. */
    @TestFactory
    List<DynamicNode> lockerSite() throws IOException {
        var root = LuaWorld.modRom().resolve("../../../../../../../..").normalize();
        var site = Files.readString(root.resolve("examples/locker/app/_site.lua"));

        try (var net = new NetworkWorld(new NetLimits())) {
            var router = NetworkWorld.at(0, 0, 0);
            net.engine.put(NodeSpec.device(router, NodeKind.ROUTER, Map.of("role", "home")));
            net.cable(NetworkWorld.at(-1, 0, 0));
            net.cable(NetworkWorld.at(1, 0, 0));
            net.cable(NetworkWorld.at(0, 0, -1));
            net.device(NetworkWorld.at(0, 0, -2), NodeKind.REGISTRY);
            // A locker's book answering on the real port.
            net.cable(NetworkWorld.at(0, 0, 1));
            var locker = NetworkWorld.at(0, 0, 2);
            net.device(locker, NodeKind.LOCKER);
            var lockerHost = net.engine.builtinHost(locker);
            lockerHost.configureStatic("eth0", Cidr.parse("192.168.1.200/24"), null, List.of());
            net.engine.lockers().attach(lockerHost.id, new LockerLuaTest.Shelf());
            var server = net.computer(1, NetworkWorld.at(-2, 0, 0));
            var visitor = net.computer(2, NetworkWorld.at(2, 0, 0));
            server.disk().makeDirectory("tutorial");
            LuaWorld.write(server.disk(), "tutorial/locker", site);
            var drive = PureLuaTest.resource("support/drive.lua") + "\n";
            server.run(drive + PureLuaTest.resource("support/tutorial/server.lua"));
            visitor.run(drive + PureLuaTest.resource("support/suite.lua") + "\n"
                    + PureLuaTest.resource("support/tutorial/visitor.lua"));
            server.computer().turnOn();
            visitor.computer().turnOn();
            net.lua.runUntil(() -> visitor.isDone() || server.failure() != null, Duration.ofSeconds(300));
            if (server.value("log") != null) System.out.println("server log: " + server.value("log"));
            assertNull(server.failure(), "server");
            assertNull(visitor.failure(), "visitor");

            var cases = new ArrayList<DynamicNode>();
            for (var i = 1; visitor.value("case%03d".formatted(i)) != null; i++) {
                var failure = visitor.value("fail%03d".formatted(i));
                cases.add(dynamicTest((String) visitor.value("case%03d".formatted(i)), () -> assertNull(failure)));
            }
            assertFalse(cases.isEmpty(), "no cases ran");
            return cases;
        }
    }

    @TestFactory
    List<DynamicNode> roughEdgesOnALoneHomeRouter() {
        try (var net = new NetworkWorld(new NetLimits())) {
            var router = NetworkWorld.at(0, 0, 0);
            net.engine.put(NodeSpec.device(router, NodeKind.ROUTER, Map.of("role", "home")));
            net.cable(NetworkWorld.at(-1, 0, 0));
            net.cable(NetworkWorld.at(0, 0, -1));
            net.device(NetworkWorld.at(0, 0, -2), NodeKind.REGISTRY);
            var computer = net.computer(1, NetworkWorld.at(-2, 0, 0));
            computer.run(PureLuaTest.resource("support/drive.lua") + "\n" + PureLuaTest.resource("support/suite.lua")
                    + "\n" + PureLuaTest.resource("support/tutorial/lone.lua"));
            computer.computer().turnOn();
            net.lua.runUntil(computer::isDone, Duration.ofSeconds(180));
            assertNull(computer.failure());
            var cases = new ArrayList<DynamicNode>();
            for (var i = 1; computer.value("case%03d".formatted(i)) != null; i++) {
                var failure = computer.value("fail%03d".formatted(i));
                cases.add(dynamicTest((String) computer.value("case%03d".formatted(i)), () -> assertNull(failure)));
            }
            assertFalse(cases.isEmpty(), "no cases ran");
            return cases;
        }
    }

    /**
     * The programs and commands of the wiki guides on providers and phone companies, taken from the pages as printed,
     * on the town they describe: the access router, the office, the exchange, two houses, the tower and a wireless
     * computer which stands for a phone. The router peripheral is {@link GuideRouter}; screen steps are done on the
     * engine, as the router's screen does them.
     */
    @TestFactory
    List<DynamicNode> providerAndPhoneCompanyPages() throws IOException {
        var blocks = blocks(guide("11-providers"));
        blocks.putAll(blocks(guide("21-phone-company")));
        var offer = blocks(guide("33-phone-apps")).get("offer-sim");
        try (var net = new NetworkWorld(new NetLimits(), LuaWorld.exampleRom())) {
            var at = NetworkWorld.at(0, 0, 0);
            net.engine.put(NodeSpec.device(at, NodeKind.ROUTER, Map.of("role", "access")));
            for (var pos : new int[][] { { -2, -1 }, { -1, -1 }, { 0, -1 }, { 0, -2 }, { 0, -3 }, { 1, 0 }, { 2, 0 },
                    { 0, 1 }, { 0, 2 }, { 0, 3 }, { 0, 4 }, { 0, 5 }, { 0, 6 } }) {
                net.cable(NetworkWorld.at(pos[0], 0, pos[1]));
            }
            net.device(NetworkWorld.at(0, 0, -4), NodeKind.REGISTRY);
            var office = net.computer(1, NetworkWorld.at(-2, 0, 0));
            var exchange = net.computer(2, NetworkWorld.at(1, 0, -3));
            // Stage 6: the tower at the end of two cables, and a wireless computer which stands for a phone.
            net.engine.put(NodeSpec.device(NetworkWorld.at(3, 0, 0), NodeKind.TOWER,
                    Map.of("channel", "TownNet", "key", "mobile123")));
            var phone = net.wireless(5, NetworkWorld.at(5, 0, 0));
            var router = net.engine.router(at);
            // The table of stage 1: South, North and East.
            address(router, 3, "10.0.0.1/24");
            address(router, 2, "10.0.1.1/24");
            address(router, 5, "10.0.2.1/24");
            var shim = new GuideRouter(net.engine, at);
            office.setPeripheral(ComputerSide.RIGHT, shim);
            exchange.setPeripheral(ComputerSide.RIGHT, new Drive());

            List<DynamicNode> cases = new ArrayList<>();
            var steps = new Steps(net, cases);
            var agent = PureLuaTest.resource("support/drive.lua") + "\n" + PureLuaTest.resource("support/suite.lua")
                    + "\n" + PureLuaTest.resource("support/tutorial/agent.lua");
            for (var node : List.of(office, exchange, phone)) {
                start(net, node, agent, blocks, offer);
            }

            steps.run("stage 1: reserved addresses for the office and the exchange", () -> {
                reserve(net, at, NetworkWorld.at(-2, 0, 0), "10.0.1.10");
                reserve(net, at, NetworkWorld.at(1, 0, -3), "10.0.1.20");
                steps.lua(office, "label('office') shell.run('ip', 'renew', 'eth0') addressed('10.0.1.10')"
                        + " contains(output('ip'), 'gw   10.0.1.1') pings('10.0.1.1')");
                steps.lua(exchange, "label('exchange') shell.run('ip', 'renew', 'eth0') addressed('10.0.1.20')");
            });

            // Stage 2: the first house, then the second, so that the first gets the first outside address.
            var houses = new ArrayList<LuaNode>();
            for (var z : new int[] { 3, 6 }) {
                net.engine.put(NodeSpec.device(NetworkWorld.at(1, 0, z), NodeKind.ROUTER, Map.of("role", "home")));
                net.cable(NetworkWorld.at(2, 0, z));
                var house = net.computer(3 + houses.size(), NetworkWorld.at(3, 0, z));
                start(net, house, agent, blocks, offer);
                houses.add(house);
                steps.run("stage 2: house " + houses.size() + " is served", () -> steps.lua(house,
                        "addressed('192.168.1.') pings('10.0.1.10')"));
            }
            var bob = houses.get(0);
            var carol = houses.get(1);

            steps.run("accounts asks for the right, then adds a customer", () -> {
                steps.lua(office, "save('accounts.lua') contains(squash(run('accounts-new')), 'Press Allow')");
                assertTrue(shim.asked(1), "the router was asked");
                shim.allow(1);
                steps.lua(office, "contains(squash(run('accounts-new')), 'bob added.')");
            });
            steps.run("the accounts commands of the page", () -> {
                steps.lua(office, """
                        local text = squash(run('accounts-use'))
                        for _, needle in ipairs({ 'bob renewed.', 'bob active 10.0.0.10', 'bob stopped.' }) do
                          contains(text, needle) end""");
                assertEquals(0, record(router, "bob").ends());
            });
            steps.run("an order is counted once", () -> steps.lua(office,
                    "local r = peripheral.find('trunkline_router') local bob = r.device('10.0.0.10').deviceId"
                            + " assert(r.setDevice(bob, { addSeconds = 86400 }, { requestId = 'order9' }))"
                            + " local once = r.device(bob).ends"
                            + " r.setDevice(bob, { addSeconds = 86400 }, { requestId = 'order9' })"
                            + " eq(r.device(bob).ends, once)"));
            steps.run("sign-in page only", () -> {
                router.setRules(new AccessRules(false, null, List.of()));
                steps.lua(bob, "eventually('10.0.1.10', true)");
                steps.lua(carol, "eventually('10.0.1.10', false) contains(output('ping', '10.0.1.10'), 'fail: restricted')");
                steps.lua(office, "shell.run('accounts', 'stop', 'bob')");
                steps.lua(bob, "eventually('10.0.1.10', false) contains(output('ping', '10.0.1.10'), 'fail: restricted')");
                steps.lua(office, "shell.run('accounts', 'renew', 'bob', '30')");
                steps.lua(bob, "eventually('10.0.1.10', true)");
            });
            steps.run("block stops everything and unblock undoes it", () -> {
                var block = "local r = peripheral.find('trunkline_router')"
                        + " assert(r.setDevice(r.device('10.0.0.10').deviceId, { blocked = %s }))";
                steps.lua(office, block.formatted(true));
                steps.lua(bob, "eventually('10.0.1.10', false) contains(output('ping', '10.0.1.10'), 'fail: firewall')");
                steps.lua(office, block.formatted(false));
                steps.lua(bob, "eventually('10.0.1.10', true)");
            });
            steps.run("stage 5: names", () -> {
                steps.lua(office, "contains(squash(run('names')), 'Registered town.craft')");
                steps.lua(bob, "contains(output('nslookup', 'town.craft'), '10.0.1.10')");
            });
            steps.run("stage 6: a phone is switched on by its address", () -> {
                steps.lua(phone, "assert(trunkline.join('wlan0', 'TownNet', 'mobile123')) addressed('10.0.2.10')"
                        + " eventually('10.0.1.20', false)");
                steps.lua(office, "local text = squash(run('accounts-phone')) contains(text, 'alice added.')"
                        + " contains(text, 'alice renewed.')");
                steps.lua(phone, "eventually('10.0.1.20', true)");
            });
            steps.run("stage 7: the name of the exchange", () -> {
                steps.lua(office, "run('phone-name')");
                steps.lua(bob, "contains(output('nslookup', 'phone.town.craft'), '10.0.1.20')");
            });
            steps.run("stage 7: the exchange of examples/", () -> {
                steps.lua(exchange, """
                        fs.makeDir('/pkg') fs.copy('/rom/examples/exchange', '/pkg/exchange')
                        drive(words('pbx-init'), function(screen)
                          screen.answer('Allow sign-up?', '')
                          screen.answer('First number', '')
                          screen.answer('Last number', '')
                          screen.answer('Numbers per computer', '')
                          screen.waitFor('Sign-up open: 1000 to 1999.')
                        end)
                        contains(squash(run('pbx-service')), 'Enabled pbxd.')
                        running('pbxd')""");
            });
            steps.run("stage 7: the exchange gets the domain key and signs", () -> {
                var key = read(office, ".trunkline/keys/town.craft.key");
                exchange.disk().makeDirectory(".trunkline/keys");
                LuaWorld.write(exchange.disk(), ".trunkline/keys/town.craft.key", key);
                steps.lua(exchange, "contains(squash(run('pbx-cert')), 'now show as verified.')");
            });
            steps.run("stage 7: the SIM questions write the card the page describes", () -> steps.lua(exchange, """
                    drive(words('sim'), function(screen)
                      screen.answer('Number [1000]', '')
                      screen.answer('Name', 'Cora')
                      screen.answer('Wi-Fi network', 'TownNet')
                      screen.answer('Its password', 'mobile123')
                      screen.answer('Another network', '')
                      screen.answer('Provider [phone.town.craft]', '')
                      screen.answer('Home page', 'https://town.craft')
                      screen.answer('Contact name', 'Help desk')
                      screen.answer('Its number', '1000')
                      screen.answer('Another contact', '')
                      screen.answer('Apps to offer', '')
                      screen.answer('Write the card?', '')
                      screen.waitFor('Number 1000')
                    end)
                    eq(written.number, '1000') eq(written.name, 'Cora') eq(written.wifi[1].name, 'TownNet')
                    eq(written.wifi[1].password, 'mobile123') eq(written.domain, 'phone.town.craft')
                    eq(written.home, 'https://town.craft') eq(written.contacts[1].number, '1000')
                    eq(written.apps, nil)"""));
            steps.run("stage 7: the SIM question for apps takes at most 4", () -> steps.lua(exchange, """
                    drive(words('sim'), function(screen)
                      screen.answer('Number [', '')
                      screen.answer('Name', '')
                      screen.answer('Wi-Fi network', '')
                      screen.answer('Provider [', '')
                      screen.answer('Home page', '')
                      screen.answer('Contact name', '')
                      screen.answer('Apps to offer', 'a.craft b.craft c.craft d.craft e.craft')
                      screen.waitFor('At most 4.')
                      screen.answer('Apps to offer', 'Dial.Town.craft, texts.town.craft')
                      screen.answer('Write the card?', '')
                      screen.waitFor('Ready. Put it in a phone.')
                    end)
                    eq(table.concat(written.apps, ' '), 'dial.town.craft texts.town.craft')"""));
            steps.run("the phone page: a card which offers an app", () -> steps.lua(exchange,
                    "contains(squash(run('offer-sim')), 'Number 1005') eq(written.apps[1], 'pocket.craft')"
                            + " eq(written.name, 'Cora')"));
            steps.run("stage 8: the sign-up page starts", () -> {
                steps.lua(office, """
                        fs.makeDir('/pkg') fs.copy('/rom/examples/provider', '/pkg/provider')
                        contains(squash(run('signup')), 'Padlock ready: town.craft')
                        save('etc/webd.cfg')
                        contains(squash(run('webd')), 'Enabled webd.')
                        running('webd')""");
                router.setRules(new AccessRules(false, "https://town.craft/", List.of()));
            });
            steps.run("stage 8: an unpaid house signs up and is switched on", () -> {
                steps.lua(carol, """
                        local page = web('GET', 'https://town.craft/')
                        contains(page, 'New here?') contains(page, 'Your internet is OFF.')
                        contains(page, 'href="sms:1000"') contains(page, 'href="tel:1000"')
                        page = web('POST', 'https://town.craft/', { name = 'carol', password = 'carol-pass-1' })
                        contains(page, 'This line belongs to carol.') contains(page, 'Your internet is OFF.')
                        page = web('POST', 'https://town.craft/', { name = 'mallory', password = 'carol-pass-1' })
                        contains(page, 'This line already belongs to carol.')
                        eventually('10.0.1.20', false)""");
                steps.lua(office, "local d = peripheral.find('trunkline_router').device('10.0.0.11')"
                        + " eq(d.state, 'closed') eq(d.name, 'carol')"
                        + " shell.run('accounts', 'new', 'carol', '10.0.0.11')"
                        + " shell.run('accounts', 'renew', 'carol', '30')");
                steps.lua(carol, "contains(web('GET', 'https://town.craft/'), 'Your internet is ON.')"
                        + " eventually('10.0.1.20', true)");
            });
            steps.run("stage 10: diagnose and remove", () -> {
                steps.lua(carol, "contains(output('diagnose', 'town.craft', '443'), 'ok')");
                steps.lua(office, "local r = peripheral.find('trunkline_router')"
                        + " assert(r.setDevice(r.device('10.0.0.11').deviceId, false))"
                        + " eq(r.device('10.0.0.11').name or '', '') eq(r.device('10.0.0.11').state, 'closed')");
            });
            return cases;
        }
    }

    private static String read(LuaNode node, String path) throws IOException {
        try (var channel = node.disk().openForRead(path)) {
            var buffer = java.nio.ByteBuffer.allocate((int) channel.size());
            while (buffer.hasRemaining() && channel.read(buffer) >= 0) { }
            return new String(buffer.array(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static void address(dev.trunkline.core.router.Router router, int side, String cidr) {
        var old = router.ports().get(side).config();
        router.setPort(side, new PortConfig(Cidr.parse(cidr), false, old.dhcp(), null, null, List.of(), true));
    }

    private static void reserve(NetworkWorld net, NodePos router, NodePos nic, String address) {
        net.engine.router(router).change(net.engine.deviceId(nic),
                new CustomerBook.Change().address(Ip4.parse(address)), CustomerBook.Options.NONE);
    }

    private static CustomerBook.Record record(dev.trunkline.core.router.Router router, String name) {
        return router.records().stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow();
    }

    private static void start(NetworkWorld net, LuaNode node, String agent, Map<String, String> blocks,
            String offer) throws IOException {
        node.disk().makeDirectory("guide");
        for (var entry : blocks.entrySet()) {
            LuaWorld.write(node.disk(), "guide/" + entry.getKey().replace('/', '_'), entry.getValue());
        }
        LuaWorld.write(node.disk(), "guide/offer-sim", offer);
        node.run(agent);
        node.computer().turnOn();
        net.lua.runUntil(() -> node.value("ready") != null || node.failure() != null, Duration.ofSeconds(60));
        assertNull(node.failure());
    }

    /** One case for each step of the page; after a failure the rest is not run. */
    private static final class Steps {
        private final NetworkWorld net;
        private final List<DynamicNode> cases;
        private String broken;
        private int count;

        Steps(NetworkWorld net, List<DynamicNode> cases) {
            this.net = net;
            this.cases = cases;
        }

        interface Body {
            void run() throws Exception;
        }

        void run(String name, Body body) {
            System.out.println("tutorial step: " + name);
            Throwable failure = null;
            if (broken == null) {
                try {
                    body.run();
                } catch (Exception | AssertionError e) {
                    failure = e;
                    broken = name;
                }
            }
            var found = failure;
            var after = broken;
            cases.add(dynamicTest(name, () -> {
                if (found != null) throw found;
                assertEquals(null, after, "not run, after the failure of");
            }));
        }

        void lua(LuaNode node, String code) {
            var id = ++count;
            node.computer().queueEvent("test_run", new Object[] { id, code });
            net.lua.runUntil(() -> node.value("result" + id) != null || node.failure() != null,
                    Duration.ofSeconds(120));
            assertNull(node.failure());
            assertEquals("ok", node.value("result" + id), node.screen());
        }
    }

    /** A disk drive beside the exchange computer; what is in it is the {@code trunkline_sim} global of its agent. */
    public static final class Drive implements IPeripheral {
        /** No floppy in it: CC's start-up asks every drive. */
        @dan200.computercraft.api.lua.LuaFunction
        public final boolean isDiskPresent() {
            return false;
        }

        @Override
        public String getType() {
            return "drive";
        }

        @Override
        public boolean equals(IPeripheral other) {
            return this == other;
        }
    }
}
