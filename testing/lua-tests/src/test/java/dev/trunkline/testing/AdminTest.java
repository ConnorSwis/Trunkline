package dev.trunkline.testing;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.router.PortConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

/** Administration, web and ease-of-use programs on real computers, two routed LANs and a registry. */
class AdminTest {
    private static final int WEST = 4;
    private static final int EAST = 5;
    private static final String WAIT_FOR_ADDRESS =
            "waitUntil('an address', function() return require('trunkline.net').localAddress() ~= nil end)\n";

    /** Two LANs behind one router. The client LAN's DHCP hands out {@code resolver} as its DNS server. */
    private static final class Lan implements AutoCloseable {
        // The examples are on the ROM, for the cases which install one as a player would.
        final NetworkWorld net = new NetworkWorld(new dev.trunkline.core.engine.NetLimits(), LuaWorld.exampleRom());
        final String west;
        final String east;
        final String resolver;
        private int column;

        Lan(boolean useOwnResolver) {
            var router = NetworkWorld.at(0, 0, 0);
            net.device(router, NodeKind.ROUTER);
            for (var x = 1; x <= 8; x++) {
                net.cable(NetworkWorld.at(-x, 0, 0));
                net.cable(NetworkWorld.at(x, 0, 0));
            }
            net.device(NetworkWorld.at(-8, 0, 1), NodeKind.REGISTRY);
            var ports = net.engine.router(router).ports();
            west = ports.get(WEST).config().address().address().toString();
            east = ports.get(EAST).config().address().address().toString();
            resolver = useOwnResolver ? prefix(west) + "2" : "10.255.0.53";
            var old = ports.get(WEST).config();
            net.engine.router(router).setPort(WEST, new PortConfig(old.address(), old.auto(), true, null, null,
                    List.of(Ip4.parse(resolver)), true));
        }

        static String prefix(String address) {
            return address.substring(0, address.lastIndexOf('.') + 1);
        }

        LuaNode west(int id) {
            column++;
            return net.computer(id, NetworkWorld.at(-column, 0, 1));
        }

        LuaNode east(int id) {
            column++;
            return net.computer(id, NetworkWorld.at(column, 0, -1));
        }

        String constants(String extra) {
            return "local GW_WEST, GW_EAST, RESOLVER = '%s', '%s', '%s'\n%s\n".formatted(west, east, resolver, extra)
                    + resource("support/drive.lua") + "\n";
        }

        void start(LuaNode node, String program) {
            node.run(program);
            node.computer().turnOn();
        }

        void until(BooleanSupplier done) {
            net.lua.runUntil(done, Duration.ofSeconds(90));
        }

        List<DynamicNode> suite(LuaNode node, String constants, String name) {
            start(node, constants + resource("support/suite.lua") + "\n" + WAIT_FOR_ADDRESS
                    + resource("suites/" + name + ".lua"));
            net.lua.runUntil(node::isDone, Duration.ofSeconds(240));
            return cases(node);
        }

        @Override
        public void close() {
            net.close();
        }
    }

    private static List<DynamicNode> cases(LuaNode node) {
        var cases = new ArrayList<DynamicNode>();
        for (var i = 1; node.value("case%03d".formatted(i)) != null; i++) {
            var failure = node.value("fail%03d".formatted(i));
            cases.add(dynamicTest((String) node.value("case%03d".formatted(i)), () -> assertNull(failure)));
        }
        assertFalse(cases.isEmpty(), "no cases ran");
        return cases;
    }

    private static String resource(String name) {
        return PureLuaTest.resource(name);
    }

    private static void startResolver(Lan lan, LuaNode node, String names) {
        lan.start(node, lan.constants("local NAMES = '" + names + "'") + resource("support/admin/resolver.lua"));
        lan.until(() -> lan.net.engine.host(node.computer().getID()).listening(53));
    }

    @TestFactory
    List<DynamicNode> aDomainMovesToANewServer() {
        try (var lan = new Lan(true)) {
            var client = lan.west(1);
            var resolver = lan.west(2);
            var older = lan.east(3);
            var newer = lan.east(4);
            var oldAddress = Lan.prefix(lan.east) + "2";
            var newAddress = Lan.prefix(lan.east) + "3";
            startResolver(lan, resolver, Lan.prefix(lan.east) + "9");
            lan.start(older, lan.constants("local SELF, WHICH = '" + oldAddress + "', 'OLD'")
                    + resource("support/admin/plainweb.lua"));
            lan.start(newer, lan.constants("local SELF, WHICH = '" + newAddress + "', 'NEW'")
                    + resource("support/admin/plainweb.lua"));
            lan.until(() -> lan.net.engine.host(3).listening(80) && lan.net.engine.host(4).listening(80));
            return lan.suite(client, lan.constants("local OLD, NEW = '" + oldAddress + "', '" + newAddress + "'"),
                    "admin_migration");
        }
    }

    @TestFactory
    List<DynamicNode> nameServerAdministration() {
        try (var lan = new Lan(true)) {
            var client = lan.west(1);
            var resolver = lan.west(2);
            var names = lan.east(3);
            var namesAddress = Lan.prefix(lan.east) + "2";
            lan.start(names, lan.constants("local NAMES = '" + namesAddress + "'") + resource("support/admin/names.lua"));
            lan.until(() -> lan.net.engine.host(3).listening(53));
            startResolver(lan, resolver, namesAddress);
            return lan.suite(client, lan.constants("local NAMES = '" + namesAddress + "'"), "admin_dns");
        }
    }

    @TestFactory
    List<DynamicNode> browserWebServerExamplesAndNetadmin() {
        try (var lan = new Lan(false)) {
            var client = lan.west(1);
            var server = lan.east(3);
            var serverAddress = Lan.prefix(lan.east) + "2";
            lan.start(server, lan.constants("local SELF = '" + serverAddress + "'")
                    + resource("support/admin/appserver.lua"));
            var host = lan.net.engine.host(3);
            lan.until(() -> host.listening(80) && host.listening(8080) && host.listening(8081) && host.listening(7000));
            return lan.suite(client, lan.constants("local SERVER = '" + serverAddress + "'"), "admin_web");
        }
    }

    @TestFactory
    List<DynamicNode> aGreyscalePocketComputerIsSetUpAndRecoversFromAReboot() {
        try (var lan = new Lan(false)) {
            var client = lan.west(1);
            var pocket = lan.net.computer(5, NetworkWorld.at(3, 0, -1), 26, 20, false);
            lan.start(pocket, lan.constants("") + resource("support/admin/setup_pocket.lua"));
            lan.until(() -> Boolean.TRUE.equals(pocket.value("rebooted")) && lan.net.engine.host(5).listening(80));
            return lan.suite(client, lan.constants(""), "admin_pocket");
        }
    }

    @TestFactory
    List<DynamicNode> netsetupStartsMailAndChatServers() {
        try (var lan = new Lan(false)) {
            var node = lan.west(1);
            return lan.suite(node, lan.constants(""), "admin_wizard");
        }
    }

    @TestFactory
    List<DynamicNode> accountsAndCodesByTextOnAWebsiteComputer() {
        try (var lan = new Lan(false)) {
            var company = lan.east(3);
            lan.start(company, lan.constants("") + resource("support/admin/phone_company.lua"));
            var host = lan.net.engine.host(3);
            lan.until(() -> host.listening(5060));
            var node = lan.west(1);
            return lan.suite(node, lan.constants(""), "admin_phonecodes");
        }
    }

    @TestFactory
    List<DynamicNode> netsetupTellsTheTruthAboutServices() {
        try (var lan = new Lan(false)) {
            var node = lan.west(1);
            return lan.suite(node, lan.constants(""), "admin_services");
        }
    }

    private static final int LEASE_SECONDS = 30;

    @TestFactory
    List<DynamicNode> aLeaseWhichNeverEndsIsShownAsSuch() {
        try (var lan = new Lan(false)) {
            lan.net.engine.registry().expiryTicks = 0;
            var node = lan.west(1);
            return lan.suite(node, lan.constants(""), "admin_forever");
        }
    }

    @TestFactory
    List<DynamicNode> domainsAreRenewedByTheirOwner() {
        try (var lan = new Lan(false)) {
            lan.net.engine.registry().expiryTicks = LEASE_SECONDS * 20;
            var node = lan.west(1);
            return lan.suite(node, lan.constants("local LEASE = " + LEASE_SECONDS), "admin_renew");
        }
    }

    @TestFactory
    List<DynamicNode> aDomainIsRenewedAtBoot() {
        try (var lan = new Lan(false)) {
            lan.net.engine.registry().expiryTicks = LEASE_SECONDS * 20;
            var node = lan.west(1);
            lan.start(node, lan.constants("local LEASE = " + LEASE_SECONDS) + resource("support/admin/renew_reboot.lua"));
            lan.net.lua.runUntil(node::isDone, Duration.ofSeconds(120));
            var expiresIn = ((Number) node.value("expiresIn")).intValue();
            return List.of(dynamicTest("the lease is fresh after the reboot",
                    () -> assertTrue(expiresIn >= LEASE_SECONDS - 6, "expires in " + expiresIn + " s")));
        }
    }

    @TestFactory
    List<DynamicNode> servicesRecoverFromRebootsAndCrashes() {
        try (var lan = new Lan(false)) {
            var node = lan.east(3);
            var address = Lan.prefix(lan.east) + "2";
            lan.start(node, lan.constants("local SELF = '" + address + "'")
                    + resource("support/suite.lua") + "\n" + resource("support/admin/service_reboot.lua"));
            lan.net.lua.runUntil(node::isDone, Duration.ofSeconds(180));
            return cases(node);
        }
    }
}
