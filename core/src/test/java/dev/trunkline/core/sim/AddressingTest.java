package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static dev.trunkline.core.sim.Sim.expectCode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.router.PortConfig;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AddressingTest {
    @Test
    void anOutOfBoxRouterAddressesItsLan() {
        var sim = new Sim();
        var hosts = sim.lan(3);
        var first = hosts.getFirst().interfaces().getFirst();
        assertTrue(first.up());
        assertEquals(Ip4.parse("10.0.1.1"), first.gateway());
        assertEquals(List.of(Ip4.REGISTRY), first.dns());
        assertEquals(24, first.address().prefix());
        assertNull(first.reason());
        assertEquals(3, hosts.stream().map(Sim::address).distinct().count());
        assertEquals(3, sim.engine.router(at(0, 0, 0)).leases().size());
        assertFalse(sim.events(1, "trunkline_link").isEmpty());
        assertEquals(List.of("connected", "dhcp"), hosts.getFirst().routes().stream().map(r -> r.source()).toList());
    }

    @Test
    void everyRouterPortGetsItsOwnSubnet() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        assertNotEquals(address(hosts[0]).value() >>> 8, address(hosts[1]).value() >>> 8);
        var prefixes = new java.util.HashSet<Cidr>();
        for (var pos : List.of(at(0, 0, 0), at(10, 0, 0))) {
            for (var port : sim.engine.router(pos).ports()) {
                if (port.config().address() != null) assertTrue(prefixes.add(port.config().address().canonical()));
            }
        }
        assertEquals(4, prefixes.size());
    }

    /** What a player does in the port dialog: another manual range, then the first one again. */
    @Test
    void computersAskAgainAtOnceWhenAPortsAddressChangesAndChangesBack() {
        var sim = new Sim();
        var hosts = sim.lan(30);
        var router = sim.engine.router(at(0, 0, 0));
        int east = 5;
        for (var subnet : List.of("10.44.0", "10.45.0", "10.44.0")) {
            router.setPort(east, new PortConfig(Cidr.parse(subnet + ".1/24"), false, true, null, null, List.of(), true));
            var wanted = Cidr.parse(subnet + ".0/24");
            sim.until(() -> hosts.stream()
                    .allMatch(h -> Sim.address(h) != null && wanted.contains(Sim.address(h))), 100);
            assertEquals(30, router.devices().stream().filter(d -> d.attached() && d.port() == east).count());
        }
    }

    @Test
    void thirtyComputersOfAHomeRouterAskAgainWithinASecond() {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0, Map.of("role", "home"));
        sim.cable(Medium.FIBER, 1, 31, 0, 0);
        var hosts = new java.util.ArrayList<HostStack>();
        for (int i = 0; i < 30; i++) hosts.add(sim.computer(i + 1, i + 1, 0, 1));
        sim.addressed(hosts.toArray(HostStack[]::new));
        var router = sim.engine.router(at(0, 0, 0));
        for (var subnet : List.of("10.44.0", "10.45.0", "10.44.0")) {
            router.setPort(5, new PortConfig(Cidr.parse(subnet + ".1/24"), false, true, null, null, List.of(), true));
            var wanted = Cidr.parse(subnet + ".0/24");
            sim.tick(20);
            assertEquals(30, hosts.stream()
                    .filter(h -> Sim.address(h) != null && wanted.contains(Sim.address(h))).count(), subnet);
        }
    }

    /** A home router's sides are one network: its computers are listed under the first side, whichever they hang on. */
    @Test
    void aHomeRouterListsItsComputersUnderItsFirstSide() {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0, Map.of("role", "home"));
        sim.cable(Medium.FIBER, 1, 3, 0, 0);
        sim.cable(Medium.FIBER, 0, 0, 0, -1);
        var hosts = new HostStack[] { sim.computer(1, 1, 0, 1), sim.computer(2, 2, 0, 1) };
        sim.addressed(hosts);
        var router = sim.engine.router(at(0, 0, 0));
        for (var subnet : List.of("10.44.0", "10.45.0", "10.44.0")) {
            router.setPort(5, new PortConfig(Cidr.parse(subnet + ".1/24"), false, true, null, null, List.of(), true));
            var wanted = Cidr.parse(subnet + ".0/24");
            sim.until(() -> java.util.Arrays.stream(hosts)
                    .allMatch(h -> Sim.address(h) != null && wanted.contains(Sim.address(h))), 100);
        }
        assertEquals(List.of(2, 2), router.devices().stream().map(d -> d.port()).toList());
        expectCode("denied", () -> router.addRoute(Cidr.parse("172.16.0.0/16"), Ip4.parse("10.44.0.9"), 1));
    }

    @Test
    void leasesAreRenewedBeforeTheyExpire() {
        var limits = new NetLimits();
        limits.dhcpLeaseTicks = 200;
        var sim = new Sim(limits);
        var host = sim.lan(1).getFirst();
        var before = address(host);
        for (int i = 0; i < 100; i++) {
            sim.tick(10);
            assertEquals(before, address(host));
        }
        assertEquals(1, sim.events(1, "trunkline_link").stream().filter(e -> e.args().size() == 2).count(),
                "a renewal must not flap the link");
    }

    @Test
    void anExpiredLeaseIsDroppedWhenTheServerIsUnreachableAndComesBackAfterwards() {
        var limits = new NetLimits();
        limits.dhcpLeaseTicks = 200;
        var sim = new Sim(limits);
        var host = sim.lan(1).getFirst();
        sim.engine.faults().loss(1);
        sim.tick(250);
        assertNull(address(host));
        sim.engine.faults().loss(0);
        sim.addressed(host);
    }

    @Test
    void dhcpSurvivesLossDuplicationAndReordering() {
        var sim = new Sim();
        sim.engine.faults().loss(0.3).duplicate(0.3).reorder(0.3);
        var hosts = sim.lan(8);
        sim.tick(100);
        assertEquals(8, hosts.stream().map(Sim::address).distinct().count());
        assertEquals(8, sim.engine.router(at(0, 0, 0)).leases().size());
    }

    @Test
    void releaseAndRenew() {
        var sim = new Sim();
        var host = sim.lan(1).getFirst();
        host.release("eth0");
        sim.tick(100);
        assertNull(address(host));
        assertTrue(sim.engine.router(at(0, 0, 0)).leases().isEmpty());
        host.renew("eth0");
        sim.addressed(host);
        expectCode("not_found", () -> host.renew("eth9"));
    }

    @Test
    void duplicateStaticAddressesDisableTheLaterClaimant() {
        var sim = new Sim();
        var hosts = sim.lan(2);
        var cidr = Cidr.parse("10.0.1.5/24");
        hosts.get(0).configureStatic("eth0", cidr, Ip4.parse("10.0.1.1"), List.of());
        hosts.get(1).configureStatic("eth0", cidr, Ip4.parse("10.0.1.1"), List.of());
        assertTrue(hosts.get(0).interfaces().getFirst().up());
        var loser = hosts.get(1).interfaces().getFirst();
        assertFalse(loser.up());
        assertEquals("address_conflict", loser.reason());
        expectCode("link_down", () -> hosts.get(1).ping(Ip4.parse("10.0.1.1"), 32));
        hosts.get(0).configureDhcp("eth0");
        assertTrue(hosts.get(1).interfaces().getFirst().up(), "the conflict clears when the other side lets go");
    }

    @Test
    void dhcpNeverOffersAnAddressAlreadyInUse() {
        var sim = new Sim();
        var first = sim.lan(1).getFirst();
        first.configureStatic("eth0", Cidr.parse("10.0.1.10/24"), Ip4.parse("10.0.1.1"), List.of());
        var second = sim.computer(2, 1, 1, 0);
        sim.addressed(second);
        assertEquals(Ip4.parse("10.0.1.11"), address(second));
    }

    @Test
    void anExhaustedPoolLeavesLaterClientsWithoutAnAddress() {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        var router = sim.engine.router(at(0, 0, 0));
        router.setPort(5, new PortConfig(Cidr.parse("10.9.0.1/24"), false, true, Ip4.parse("10.9.0.20"),
                Ip4.parse("10.9.0.21"), List.of(), true));
        sim.cable(Medium.FIBER, 1, 4, 0, 0);
        var hosts = new dev.trunkline.core.host.HostStack[] {
                sim.computer(1, 1, 0, 1), sim.computer(2, 2, 0, 1), sim.computer(3, 3, 0, 1) };
        sim.tick(300);
        assertEquals(2, java.util.Arrays.stream(hosts).filter(h -> address(h) != null).count());
    }

    @Test
    void invalidConfigurationIsRejected() {
        var sim = new Sim();
        var host = sim.lan(1).getFirst();
        for (var bad : new String[] { "10.0.1.0/24", "10.0.1.255/24", "10.255.0.53/24", "127.0.0.1/8", "224.0.0.1/24" }) {
            expectCode("invalid", () -> host.configureStatic("eth0", Cidr.parse(bad), null, List.of()));
        }
        expectCode("invalid", () -> host.configureStatic("eth0", Cidr.parse("10.0.1.5/24"), Ip4.parse("10.0.2.1"), List.of()));
        var router = sim.engine.router(at(0, 0, 0));
        expectCode("invalid", () -> router.setPort(0,
                new PortConfig(Cidr.parse("10.255.1.1/24"), false, true, null, null, List.of(), true)));
    }

    @Test
    void aSegmentWithoutARouterReportsWhy() {
        var sim = new Sim();
        var host = sim.computer(1, 0, 0, 0);
        assertEquals("no_link", host.interfaces().getFirst().reason());
        expectCode("link_down", () -> host.ping(Ip4.parse("10.0.1.1"), 32));
        sim.computer(2, 1, 0, 0);
        assertEquals("no_dhcp_server", host.interfaces().getFirst().reason());
        expectCode("no_address", () -> host.ping(Ip4.parse("10.0.1.1"), 32));
    }

    @Test
    void cableRunsAreLimitedPerMediumAndRefreshedByActiveDevices() {
        for (var medium : new Medium[] { Medium.COPPER, Medium.FIBER }) {
            var sim = new Sim();
            sim.device(NodeKind.ROUTER, 0, 0, 0);
            sim.cable(medium, 1, 65, 0, 0);
            var host = sim.computer(1, 66, 0, 0);
            sim.tick(60);
            assertEquals(medium == Medium.FIBER, address(host) != null, medium.name());
        }
        var repeated = new Sim();
        repeated.device(NodeKind.ROUTER, 0, 0, 0);
        repeated.cable(Medium.COPPER, 1, 64, 0, 0);
        repeated.device(NodeKind.SWITCH, 65, 0, 0);
        repeated.cable(Medium.COPPER, 66, 120, 0, 0);
        repeated.addressed(repeated.computer(1, 121, 0, 0));
    }

    @Test
    void differentMediaDoNotJoinAndClosedFacesDoNotConnect() {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        sim.cable(Medium.COPPER, 1, 2, 0, 0);
        sim.cable(Medium.FIBER, 3, 4, 0, 0);
        var host = sim.computer(1, 5, 0, 0);
        sim.tick(60);
        assertNull(address(host));
        sim.cable(Medium.COPPER, 3, 4, 0, 0);
        sim.addressed(host);
        sim.engine.put(new NodeSpec(at(0, 0, 0), NodeKind.ROUTER, Medium.NONE, 0, Map.of()));
        assertFalse(host.interfaces().getFirst().reason() == null && sim.engine.router(at(0, 0, 0)).ports().get(5).linked());
    }

    @Test
    void removingABlockCutsThePathAndTheGraphIsIndexedByChunk() {
        var sim = new Sim();
        var host = sim.lan(2).get(1);
        assertEquals("ok", sim.ping(host, Ip4.parse("10.0.1.1")));
        long version = sim.engine.graphVersion();
        sim.engine.remove(at(1, 0, 0));
        assertTrue(sim.engine.graphVersion() > version);
        assertEquals("unreachable", sim.ping(host, Ip4.parse("10.0.1.1")));
        assertEquals(5, sim.engine.nodesInChunk("overworld", 0, 0).size());
        assertTrue(sim.engine.nodesInChunk("overworld", 3, 3).isEmpty());
    }

    @Test
    void aLoopOfSwitchesDoesNotMultiplyPackets() {
        var sim = new Sim();
        for (int x = 0; x < 3; x++) {
            for (int z = 0; z < 3; z++) sim.device(NodeKind.SWITCH, x, 0, z);
        }
        sim.device(NodeKind.ROUTER, -1, 0, 0);
        var a = sim.computer(1, 3, 0, 0);
        var b = sim.computer(2, 3, 0, 2);
        sim.addressed(a, b);
        var socket = b.datagramOpen(9);
        a.datagramSend(a.datagramOpen(0).id(), Ip4.BROADCAST, 9, new byte[] { 1 });
        sim.tick(5);
        assertTrue(b.datagramReceive(socket.id()) != null);
        assertNull(b.datagramReceive(socket.id()));
        assertEquals(0, sim.engine.metrics().inFlight());
    }
}
