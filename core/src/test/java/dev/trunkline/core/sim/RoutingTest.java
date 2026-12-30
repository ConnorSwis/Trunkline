package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static dev.trunkline.core.sim.Sim.expectCode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.Check;
import dev.trunkline.core.engine.DropReason;
import dev.trunkline.core.firewall.Rule;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.core.router.RouteEntry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RoutingTest {
    private static final int WEST = 4;
    private static final int EAST = 5;

    @SuppressWarnings("unchecked")
    private static List<String> traceHops(Sim sim, dev.trunkline.core.host.HostStack from, Ip4 to) {
        int id = from.trace(to);
        sim.until(() -> !sim.events(from.id, "trunkline_trace").isEmpty(), 600);
        var event = sim.events(from.id, "trunkline_trace").getFirst();
        assertEquals(id, event.args().getFirst());
        return ((List<Map<String, Object>>) event.args().get(1)).stream().map(h -> (String) h.get("address")).toList();
    }

    @Test
    void automaticRoutesConnectTwoRoutersAndTraceShowsTheHops() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var target = address(hosts[1]);
        assertEquals("ok", sim.ping(hosts[0], target));
        var hops = traceHops(sim, hosts[0], target);
        assertEquals(3, hops.size());
        assertEquals(hosts[0].interfaces().getFirst().gateway().toString(), hops.get(0));
        assertEquals(target.toString(), hops.get(2));
        var router = sim.engine.router(at(0, 0, 0));
        assertTrue(router.routes().stream().anyMatch(r -> r.source() == RouteEntry.Source.AUTO && r.prefix().contains(target)));
        assertEquals(1, router.neighbours().size());
        assertTrue(router.ports().get(EAST).txPackets() > 0);
        assertTrue(sim.engine.metrics().forwarded() > 0);
    }

    @Test
    void pingReportsTimeToLiveNoRouteAndAbsentHosts() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var target = address(hosts[1]);
        assertEquals("ttl_expired", sim.ping(hosts[0], target, 1));
        assertEquals("no_route", sim.ping(hosts[0], Ip4.parse("10.200.0.1")));
        assertEquals("unreachable", sim.ping(hosts[0], new Ip4(target.value() + 100)));
        hosts[1].stop();
        assertEquals("host_down", sim.ping(hosts[0], target));
        hosts[1].start();
        assertEquals("ok", sim.ping(hosts[0], target));
    }

    @Test
    void aDetachedComputerIsReportedAsDownRatherThanUnknown() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var target = address(hosts[1]);
        sim.engine.detachNic(2, "eth0");
        assertEquals("host_down", sim.ping(hosts[0], target));
    }

    @Test
    void staticRoutesThatPointAtEachOtherAreCutAsALoop() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var a = sim.engine.router(at(0, 0, 0));
        var b = sim.engine.router(at(10, 0, 0));
        var prefix = Cidr.parse("172.16.0.0/16");
        a.addRoute(prefix, b.ports().get(WEST).config().address().address(), 1);
        b.addRoute(prefix, a.ports().get(EAST).config().address().address(), 1);
        long hopsBefore = sim.engine.metrics().hops();
        assertEquals("loop", sim.ping(hosts[0], Ip4.parse("172.16.1.1")));
        assertTrue(sim.engine.metrics().hops() - hopsBefore < 10, "the loop must end at the second visit");
        assertEquals(1, sim.engine.metrics().drops(DropReason.ROUTE_LOOP));
        assertEquals(0, sim.engine.metrics().drops(DropReason.TTL_EXPIRED));
        expectCode("exists", () -> a.addRoute(prefix, Ip4.parse("10.0.1.1"), 1));
        a.removeRoute(prefix);
        assertEquals("no_route", sim.ping(hosts[0], Ip4.parse("172.16.1.1")));
        expectCode("not_found", () -> a.removeRoute(prefix));
    }

    @Test
    void firewallRulesAreOrderedAndReported() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var target = address(hosts[1]);
        var router = sim.engine.router(at(0, 0, 0));
        var deny = new Rule(false, "icmp", null, Cidr.parse(target + "/32"), 0, 0);
        router.setFirewall(List.of(deny));
        assertEquals("firewall", sim.ping(hosts[0], target));
        var checks = sim.engine.diagnose(1, target, 0);
        assertTrue(checks.stream().anyMatch(c -> c.name().equals("path")), checks.toString());
        router.setFirewall(List.of(new Rule(true, "icmp", null, null, 0, 0), deny));
        assertEquals("ok", sim.ping(hosts[0], target));
        router.setFirewall(List.of(new Rule(false, "datagram", null, null, 100, 200)));
        var inside = hosts[1].datagramOpen(150);
        var outside = hosts[1].datagramOpen(201);
        var socket = hosts[0].datagramOpen(0);
        hosts[0].datagramSend(socket.id(), target, 150, new byte[1]);
        hosts[0].datagramSend(socket.id(), target, 201, new byte[1]);
        sim.tick(5);
        assertTrue(hosts[1].datagramReceive(inside.id()) == null);
        assertTrue(hosts[1].datagramReceive(outside.id()) != null);
        assertEquals(1, router.ports().get(WEST).drops() - 1, "one ICMP ping and one datagram were blocked");
        router.setFirewall(List.of(new Rule(false, null, null, null, 0, 0)));
        int sid = hosts[0].connect(target, 80);
        sim.until(() -> !sim.events(1, "trunkline_closed").isEmpty(), 40);
        assertEquals(List.of(sid, "firewall"), sim.events(1, "trunkline_closed").getFirst().args());
    }

    @Test
    void anotherOwnersPrefixIsNotAnnouncedUnlessBothRoutersTrustEachOther() {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0, Map.of("owner", "alice"));
        sim.device(NodeKind.ROUTER, 10, 0, 0, Map.of("owner", "bob"));
        sim.device(NodeKind.ROUTER, 5, 0, 1, Map.of("owner", "mallory"));
        sim.cable(Medium.COPPER, 1, 9, 0, 0);
        sim.device(NodeKind.SWITCH, -1, 0, 0);
        sim.device(NodeKind.SWITCH, 11, 0, 0);
        var alice = sim.computer(1, -2, 0, 0);
        var bob = sim.computer(2, 12, 0, 0);
        sim.addressed(alice, bob);
        var victim = address(bob);
        var stolen = new Cidr(new Ip4((victim.value() & 0xFFFFFF00) + 129), 25);
        sim.device(NodeKind.SWITCH, 5, 0, 2);
        sim.engine.router(at(5, 0, 1)).setPort(3, new PortConfig(stolen, false, false, null, null, List.of(), true));
        var routes = sim.engine.router(at(0, 0, 0)).routes();
        assertTrue(routes.stream().noneMatch(r -> r.prefix().equals(stolen.canonical())), routes.toString());
        assertEquals("ok", sim.ping(alice, victim));

        var a = sim.engine.router(at(0, 0, 0));
        var m = sim.engine.router(at(5, 0, 1));
        a.trust(m.deviceId(), true);
        assertTrue(a.routes().stream().noneMatch(r -> r.prefix().equals(stolen.canonical())), "one-sided trust");
        m.trust(a.deviceId(), true);
        assertTrue(a.routes().stream().anyMatch(r -> r.prefix().equals(stolen.canonical())));
    }

    @Test
    void theShortestPathIsChosenAndRoutingRecoversWhenALinkIsCut() {
        var sim = new Sim();
        // A triangle of routers joined by backbone-free cable: A-B direct, and A-C-B as the detour.
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        sim.device(NodeKind.ROUTER, 10, 0, 0);
        sim.device(NodeKind.ROUTER, 0, 0, 10);
        sim.cable(Medium.COPPER, 1, 9, 0, 0);
        for (int z = 1; z <= 9; z++) sim.cable(Medium.COPPER, 0, 0, 0, z);
        for (int x = 1; x <= 10; x++) sim.cable(Medium.COPPER, x, x, 0, 10);
        for (int z = 1; z <= 9; z++) sim.cable(Medium.COPPER, 10, 10, 0, z);
        sim.device(NodeKind.SWITCH, -1, 0, 0);
        sim.device(NodeKind.SWITCH, 11, 0, 0);
        var a = sim.computer(1, -2, 0, 0);
        var b = sim.computer(2, 12, 0, 0);
        sim.addressed(a, b);
        assertEquals(3, traceHops(sim, a, address(b)).size());
        sim.engine.remove(at(5, 0, 0));
        sim.events.clear();
        assertEquals(4, traceHops(sim, a, address(b)).size());
    }

    @Test
    void aPartitionStopsTrafficAndHealingRestoresIt() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var target = address(hosts[1]);
        sim.engine.faults().partition(java.util.Set.of(at(10, 0, 0), at(11, 0, 0), at(12, 0, 0)));
        assertEquals("timeout", sim.ping(hosts[0], target));
        assertTrue(sim.engine.metrics().drops(DropReason.PARTITIONED) > 0);
        sim.engine.faults().heal();
        assertEquals("ok", sim.ping(hosts[0], target));
    }

    @Test
    void diagnoseSeparatesPathHostAndProgram() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var target = address(hosts[1]);
        var ok = sim.engine.diagnose(1, target, 80);
        assertEquals(List.of("interface", "link", "address", "path", "host", "program"), ok.stream().map(Check::name).toList());
        assertEquals(List.of(true, true, true, true, true, false), ok.stream().map(Check::ok).toList());
        hosts[1].listen(80, 1);
        assertTrue(sim.engine.diagnose(1, target, 80).getLast().ok());
        hosts[1].stop();
        var down = sim.engine.diagnose(1, target, 80);
        assertTrue(down.get(3).ok() && !down.get(4).ok(), down.toString());
        assertTrue(sim.engine.diagnoseDevice(at(0, 0, 0)).stream().allMatch(Check::ok));
    }

    @Test
    void wirelessClientsJoinInRangeAndRoamOut() {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        sim.device(NodeKind.ACCESS_POINT, 1, 0, 0, Map.of("ssid", "cafe", "key", "secret"));
        var id = sim.engine.newDeviceId();
        sim.engine.attachWireless(7, "wlan0", id, at(10, 0, 0));
        var pocket = sim.engine.host(7);
        sim.tick(20);
        assertEquals("no_link", pocket.interfaces().getFirst().reason());
        sim.engine.configureWireless(7, "wlan0", "cafe", "wrong");
        sim.tick(20);
        assertEquals("no_link", pocket.interfaces().getFirst().reason());
        sim.engine.configureWireless(7, "wlan0", "cafe", "secret");
        sim.addressed(pocket);
        assertEquals("ok", sim.ping(pocket, pocket.interfaces().getFirst().gateway()));
        assertEquals(1, sim.engine.clients(at(1, 0, 0)).size());
        sim.engine.moveWireless(7, "wlan0", at(500, 0, 0));
        expectCode("link_down", () -> pocket.ping(Ip4.parse("10.0.1.1"), 32));
        assertTrue(sim.engine.clients(at(1, 0, 0)).isEmpty());
        sim.engine.moveWireless(7, "wlan0", at(5, 0, 0));
        sim.addressed(pocket);
    }

    @Test
    void towersBackhaulAndBackboneTerminalsBridgeDimensions() {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        sim.device(NodeKind.TOWER, 1, 0, 0, Map.of("channel", "7"));
        sim.device(NodeKind.TOWER, 301, 0, 0, Map.of("channel", "7"));
        var far = sim.computer(1, 302, 0, 0);
        sim.tick(60);
        assertTrue(address(far) == null, "out of tower range without masts");
        for (int y = 1; y <= 3; y++) {
            sim.device(NodeKind.TOWER_MAST, 1, y, 0);
            sim.device(NodeKind.TOWER_MAST, 301, y, 0);
        }
        sim.addressed(far);
        assertEquals("ok", sim.ping(far, far.interfaces().getFirst().gateway()));

        var nether = new dev.trunkline.core.graph.NodePos("nether", 0, 0, 0);
        sim.device(NodeKind.BACKBONE, -1, 0, 0, Map.of("pair", nether.toString()));
        sim.engine.put(dev.trunkline.core.graph.NodeSpec.device(nether, NodeKind.BACKBONE, Map.of("pair", at(-1, 0, 0).toString())));
        var nic = new dev.trunkline.core.graph.NodePos("nether", 1, 0, 0);
        sim.engine.put(dev.trunkline.core.graph.NodeSpec.device(nic, NodeKind.NIC));
        sim.engine.attachNic(2, "eth0", nic);
        var other = sim.engine.host(2);
        sim.addressed(other);
        assertEquals("ok", sim.ping(other, other.interfaces().getFirst().gateway()));
    }
}
