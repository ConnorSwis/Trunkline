package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.host.HostListener;
import dev.trunkline.core.host.HostStack;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** What wakes the engine, what it leaves alone, and what it does at its limits. */
class EngineWorkTest {
    private final Sim sim = new Sim();

    private NetworkPair lanWithSpur() {
        var hosts = sim.lan(2);
        return new NetworkPair(hosts.get(0), hosts.get(1));
    }

    private record NetworkPair(HostStack a, HostStack b) {
    }

    @Test
    void cablesWhichEndNowhereChangeNothing() {
        lanWithSpur();
        sim.tick(5);
        var before = sim.engine.work();
        for (int z = 1; z <= 30; z++) {
            sim.cable(Medium.FIBER, 0, 0, 5, z + 10);
            sim.tick(1);
        }
        sim.engine.remove(at(0, 5, 40));
        sim.tick(30);
        assertEquals(before, sim.engine.work());
    }

    @Test
    void newCablesWaitForTheBuildToPauseButNotForEver() {
        sim.device(NodeKind.SWITCH, 0, 0, 0);
        sim.device(NodeKind.SWITCH, 100, 0, 0);
        // A switch above every place, so that no cable laid below ends nowhere.
        for (int x = 99; x >= 80; x--) {
            sim.device(NodeKind.SWITCH, x, 1, 0);
        }
        sim.tick(1);
        long builds = sim.engine.work().topologyBuilds();
        for (int x = 99; x >= 80; x--) {
            sim.cable(Medium.FIBER, x, x, 0, 0);
            sim.tick(1);
        }
        long during = sim.engine.work().topologyBuilds() - builds;
        assertTrue(during >= 1 && during <= 2, "built " + during + " times while cables were being laid");
        sim.tick(5);
        assertTrue(sim.engine.work().topologyBuilds() - builds <= 3);
    }

    @Test
    void aRemovalActsAtOnce() {
        var pair = lanWithSpur();
        var gateway = Ip4.parse("10.0.1.1");
        assertEquals("ok", sim.ping(pair.a, gateway));
        sim.engine.remove(at(1, 0, 0));
        // Without a tick: the next use sees it. The two computers touch each other and stay linked, so the
        // link itself stays up; what the removed cable carried is the way to the router.
        assertEquals("unreachable", sim.ping(pair.a, gateway));
    }

    @Test
    void manyBlockChangesBetweenTwoLooksRebuildOnceAndARunPlacedAndUsedAtOnceWorks() {
        var pair = lanWithSpur();
        for (int x = 0; x < 12; x++) sim.device(NodeKind.SWITCH, x, 8, 8);
        sim.cable(Medium.COPPER, 0, 11, 9, 8);
        sim.tick(10);
        long before = sim.engine.work().refreshes();
        for (int x = 0; x < 12; x++) sim.engine.remove(at(x, 9, 8));
        sim.cable(Medium.COPPER, 0, 11, 9, 8);
        sim.tick(1);
        assertEquals(before + 1, sim.engine.work().refreshes());
        // Cut and put back with no tick between: whoever looks sees it.
        sim.engine.remove(at(1, 0, 0));
        assertEquals("unreachable", sim.ping(pair.a, Ip4.parse("10.0.1.1")));
        sim.cable(Medium.FIBER, 1, 1, 0, 0);
        // A newly laid cable waits for the build to pause, as it always has.
        sim.tick(sim.engine.limits().topologyDebounceTicks);
        assertEquals("ok", sim.ping(pair.a, Ip4.parse("10.0.1.1")));
    }

    @Test
    void listingWhatIsOnARouterLooksOnlyAtItsOwnNetworks() {
        var hosts = sim.lan(3);
        // Forty computers on a network of their own, far away.
        sim.device(NodeKind.SWITCH, 0, 0, 100);
        sim.cable(Medium.FIBER, 1, 40, 0, 100);
        for (int i = 0; i < 40; i++) sim.computer(100 + i, i + 1, 0, 101);
        sim.tick(5);
        var router = sim.engine.router(at(0, 0, 0));
        var devices = router.devices();
        assertEquals(hosts.size(), devices.stream().filter(d -> d.attached()).count());
        long before = sim.engine.interfaceLooks();
        router.devices();
        long looked = sim.engine.interfaceLooks() - before;
        assertTrue(looked <= hosts.size(), "looked at " + looked + " interfaces");
    }

    @Test
    void computersWithFixedAddressesLeaveNothingScheduled() {
        var pair = lanWithSpur();
        pair.a.configureStatic("eth0", Cidr.parse("192.168.7.2/24"), null, List.of());
        pair.b.configureStatic("eth0", Cidr.parse("192.168.7.3/24"), null, List.of());
        sim.tick(10);
        var scheduled = sim.engine.gauges().stream().filter(g -> g.id().equals("hosts_scheduled")).findFirst()
                .orElseThrow();
        assertEquals(0, scheduled.value());
        assertEquals("ok", sim.ping(pair.a, address(pair.b)));
    }

    @Test
    void leasesGivenTogetherAreRenewedAtDifferentTimes() {
        var limits = new NetLimits();
        limits.dhcpLeaseTicks = 1600;
        var sim = new Sim(limits);
        var hosts = sim.lan(20);
        var left = new ArrayList<Long>();
        for (var host : hosts) left.add((long) host.interfaces().getFirst().leaseSeconds());
        var renewedAt = new HashSet<Long>();
        for (int i = 0; i < 1200; i++) {
            sim.tick(1);
            for (int h = 0; h < hosts.size(); h++) {
                long now = hosts.get(h).interfaces().getFirst().leaseSeconds();
                if (now > left.get(h) + 1) renewedAt.add(sim.tick);
                left.set(h, now);
            }
        }
        assertTrue(renewedAt.size() > 5, "renewals at " + renewedAt);
        for (var host : hosts) assertTrue(address(host) != null);
    }

    @Test
    void theTimeBudgetDelaysWorkAndLosesNone() {
        var limits = new NetLimits();
        limits.netMillisPerTick = 1;
        var sim = new Sim(limits);
        var hosts = sim.lan(60);
        var clock = new AtomicLong();
        // Every look at the clock takes a millisecond, so each tick is over budget at its first look.
        sim.engine.setNanoClock(() -> clock.getAndAdd(1_000_000));
        var pings = new ArrayList<Integer>();
        for (int i = 0; i < 60; i++) pings.add(hosts.get(i).ping(address(hosts.get((i + 1) % 60)), 32));
        sim.until(() -> hosts.stream().allMatch(h -> sim.events(h.id, "trunkline_ping").size() == 1), 400);
        for (var host : hosts) {
            assertEquals(true, sim.events(host.id, "trunkline_ping").getFirst().args().get(1));
        }
    }

    @Test
    void manyAddressRequestsInOneTickAreAllAnswered() {
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        sim.cable(Medium.FIBER, 1, 201, 0, 0);
        var hosts = new ArrayList<HostStack>();
        for (int i = 0; i < 200; i++) hosts.add(sim.computer(i + 1, i + 1, 0, 1));
        sim.addressed(hosts.toArray(HostStack[]::new));
        assertEquals(200, hosts.stream().map(Sim::address).distinct().count());
        assertTrue(sim.engine.work().refreshes() < 10, sim.engine.work().toString());
    }

    @Test
    void settingsOfForgottenHandheldsDoNotPileUp() {
        var limits = new NetLimits();
        limits.maxSavedInterfaces = 16;
        var sim = new Sim(limits);
        var kept = new DeviceId(0x0200_0000_0001L);
        sim.engine.attachWireless(1, "wlan0", kept, at(0, 0, 0));
        sim.engine.host(1).configureStatic("wlan0", Cidr.parse("192.168.9.9/24"), null, List.of());
        sim.engine.detachNic(1, "wlan0");
        for (int i = 0; i < 100; i++) {
            sim.engine.attachWireless(2, "wlan0", new DeviceId(0x0200_0000_1000L + i), at(0, 0, 0));
            sim.engine.detachNic(2, "wlan0");
            sim.tick(1);
        }
        var saved = sim.engine.save().getTrees("interfaces");
        assertTrue(saved.size() <= 16 + 16 / 8 + 1, "saved " + saved.size());
        assertTrue(saved.stream().anyMatch(t -> t.getLong("device") == kept.value()), "a fixed address was lost");
        assertTrue(saved.stream().anyMatch(t -> t.getLong("device") == 0x0200_0000_1000L + 99));
    }

    @Test
    void theEndOfAServiceIsToldWhenItsTimeComes() throws Exception {
        var clock = new AtomicLong(1_000_000);
        sim.engine.setWallClock(clock::get);
        var hosts = sim.twoRouters();
        var told = new ArrayList<String>();
        try (var observer = sim.engine.observeDevices(notice -> told.add(notice.what()))) {
            var device = hosts[0].interfaces().getFirst().deviceId();
            sim.engine.router(at(0, 0, 0)).change(device, new Change().ends(2_000_000));
            sim.tick(5);
            assertTrue(!told.contains("ended"), told.toString());
            clock.set(2_000_001);
            sim.tick(2);
            assertEquals(1, told.stream().filter("ended"::equals).count(), told.toString());
        }
    }

    @Test
    void hostsLeftOverByTheTimeBudgetAreServedFirstInTheNextTick() {
        var limits = new NetLimits();
        limits.netMillisPerTick = 1;
        var sim = new Sim(limits);
        var seen = new HashSet<Integer>();
        for (int i = 1; i <= 40; i++) {
            int id = i;
            sim.computer(id, i * 3, 1, 0).setListener(new HostListener() {
                @Override
                public void event(String name, Object... args) {
                }

                @Override
                public void tick(long now) {
                    seen.add(id);
                }
            });
        }
        var clock = new AtomicLong();
        sim.engine.setNanoClock(() -> clock.getAndAdd(1_000_000));
        // Every host listens, so every tick asks for all of them and serves only the first few.
        sim.tick(5);
        assertEquals(40, seen.size(), "some were never served: " + seen);
    }

    @Test
    void aLeaseWhichRunsOutIsToldWithoutAnybodyAsking() {
        var wall = new AtomicLong(1_700_000_000_000L);
        sim.engine.setWallClock(wall::get);
        var states = new ArrayList<String>();
        var access = sim.engine.baseAccess();
        access.observe(notice -> states.add(notice.state()));
        access.setLease(at(0, 0, 0), "isp.craft", 0, -1, wall.get() + 1000, false);
        sim.tick(2);
        wall.addAndGet(2000);
        sim.tick(1);
        assertEquals("ended", states.getLast(), states.toString());
    }

    @Test
    void serviceAndSettingsAreToldAsTheyChange() {
        var hosts = sim.twoRouters();
        var router = sim.engine.router(at(0, 0, 0));
        var device = router.deviceAt(address(hosts[0]));
        var told = new ArrayList<String>();
        sim.engine.observeDevices(notice -> told.add(notice.what()));
        router.change(device, new Change().bytes(1000));
        router.change(device, new Change().noService());
        assertTrue(router.forget(device));
        assertTrue(!router.forget(device));
        assertEquals(2, told.stream().filter("service"::equals).count(), told.toString());
        assertEquals(3, told.stream().filter("config"::equals).count(), told.toString());
        told.clear();
        router.change(device, new Change().bytes(80));
        sim.addressed(hosts);
        assertEquals("ok", sim.ping(hosts[0], address(hosts[1])));
        assertEquals(1, told.stream().filter("used_up"::equals).count(), told.toString());
    }

    @Test
    void aSnapshotKeepsTheTreesOfBlocksWhichDidNotChange() {
        lanWithSpur();
        sim.tick(5);
        var first = sim.engine.save().getTrees("nodes");
        var again = sim.engine.save().getTrees("nodes");
        for (int i = 0; i < first.size(); i++) org.junit.jupiter.api.Assertions.assertSame(first.get(i), again.get(i));
        // A block which changed, came or went is seen.
        sim.engine.put(dev.trunkline.core.graph.NodeSpec.device(at(1, 0, 1), NodeKind.NIC,
                java.util.Map.of("owner", "someone")));
        sim.device(NodeKind.SWITCH, 50, 0, 0);
        sim.engine.remove(at(2, 0, 1));
        var changed = sim.engine.save().getTrees("nodes");
        var copy = dev.trunkline.core.engine.NetEngine.load(new NetLimits(), 1, sim::record,
                PersistenceTest.copy(sim.engine.save())).save().getTrees("nodes");
        assertEquals(PersistenceTest.describe(new dev.trunkline.core.persist.Tree().put("nodes", copy)),
                PersistenceTest.describe(new dev.trunkline.core.persist.Tree().put("nodes", changed)));
        assertEquals(first.size(), changed.size());
    }
}
