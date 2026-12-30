package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.router.Router;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Names, address reservations and blocked devices of a router. */
class RouterNamesTest {
    /** The network card of a computer, as either router lists it. */
    private static DeviceId device(Sim sim, HostStack host) {
        return java.util.stream.Stream.of(at(0, 0, 0), at(10, 0, 0))
                .flatMap(pos -> sim.engine.router(pos).devices().stream())
                .filter(d -> d.attached() && d.hostId() == host.id).findFirst().orElseThrow().id();
    }

    @Test
    void namesAreCheckedListedAndSaved() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        sim.addressed(hosts);
        var router = sim.engine.router(at(0, 0, 0));
        int before = router.revision();
        router.setName("  Home  ");
        router.setPortName(4, "Workshop");
        router.change(device(sim, hosts[0]), new Change().name("Till"));
        assertTrue(router.revision() > before);
        assertThrows(NetException.class, () -> router.setName("x".repeat(33)));
        assertThrows(NetException.class, () -> router.setPortName(0, "a\nb"));
        assertThrows(NetException.class, () -> router.setPortName(6, "no"));
        assertThrows(NetException.class, () -> router.change(device(sim, hosts[0]), new Change().name("\u00A7kmagic")));

        var mine = router.devices().stream().filter(Router.Device::attached).toList();
        assertEquals(1, mine.size(), mine.toString());
        assertEquals(device(sim, hosts[0]), mine.getFirst().id());
        assertEquals(address(hosts[0]), mine.getFirst().address());

        var next = new Sim();
        next.engine = NetEngine.load(new NetLimits(), 3, next::record, sim.engine.save());
        var loaded = next.engine.router(at(0, 0, 0));
        assertEquals("Home", loaded.name());
        assertEquals("Workshop", loaded.portName(4));
        assertEquals("Till", loaded.record(device(sim, hosts[0])).name());
        var remembered = loaded.devices().stream().filter(d -> d.id().equals(device(sim, hosts[0]))).findFirst().orElseThrow();
        assertTrue(!remembered.attached() && remembered.port() == -1, "a named device which is away is still listed");
    }

    @Test
    void aReservedAddressIsGivenToItsDeviceAndToNobodyElse() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        sim.addressed(hosts);
        var router = sim.engine.router(at(0, 0, 0));
        var subnet = address(hosts[0]).value() & 0xFFFFFF00;
        var wanted = new Ip4(subnet + 77);
        router.change(device(sim, hosts[0]), new Change().address(wanted));
        sim.until(() -> wanted.equals(address(hosts[0])), 400);
        assertThrows(NetException.class, () -> router.change(device(sim, hosts[1]), new Change().address(wanted)));
        assertThrows(NetException.class, () -> router.change(device(sim, hosts[1]), new Change().address(Ip4.parse("192.168.1.5"))));
        assertThrows(NetException.class, () -> router.change(device(sim, hosts[1]), new Change().address(new Ip4(subnet + 1))));
        assertThrows(NetException.class, () -> router.change(device(sim, hosts[1]), new Change().address(new Ip4(subnet + 255))));

        // Reserving the address another computer holds moves that computer away.
        var taken = address(hosts[0]);
        var other = sim.computer(7, -1, 0, 1);
        sim.addressed(other);
        var first = device(sim, hosts[0]);
        router.change(first, new Change().address(null));
        assertNull(router.record(first).address());
        router.change(new DeviceId(5), new Change().address(taken));
        sim.until(() -> address(hosts[0]) != null && !taken.equals(address(hosts[0])), 400);
    }

    @Test
    void aBlockedDeviceReachesNothingThroughTheRouterUntilUnblocked() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        sim.addressed(hosts);
        var router = sim.engine.router(at(0, 0, 0));
        assertEquals("ok", sim.ping(hosts[0], address(hosts[1])));
        router.change(device(sim, hosts[0]), new Change().blocked(true));
        assertTrue(!"ok".equals(sim.ping(hosts[0], address(hosts[1]))), "sending");
        assertTrue(!"ok".equals(sim.ping(hosts[1], address(hosts[0]))), "receiving");
        router.change(device(sim, hosts[0]), new Change().blocked(false));
        assertEquals("ok", sim.ping(hosts[0], address(hosts[1])));
        assertEquals("ok", sim.ping(hosts[1], address(hosts[0])));
    }

    @Test
    void severalChangesMadeTogetherAreOneRevision() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var router = sim.engine.router(at(0, 0, 0));
        var id = device(sim, hosts[0]);
        var wanted = new Ip4((address(hosts[0]).value() & 0xFFFFFF00) + 77);
        int before = router.revision();
        sim.engine.locked(() -> {
            router.change(id, new Change().address(wanted));
            router.change(id, new Change().name("Till"));
            return null;
        });
        assertEquals(before + 1, router.revision(), "an undo based on the next revision must still apply");
        router.change(id, new Change().blocked(true));
        assertEquals(before + 2, router.revision());
    }

    @Test
    void aBlockedDeviceBehindAnotherRouterIsStillBlocked() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var router = sim.engine.router(at(0, 0, 0));
        assertEquals("ok", sim.ping(hosts[1], address(hosts[0])));
        router.change(device(sim, hosts[1]), new Change().blocked(true));
        assertTrue(!"ok".equals(sim.ping(hosts[1], address(hosts[0]))), "sending");
        assertTrue(!"ok".equals(sim.ping(hosts[0], address(hosts[1]))), "receiving");
        router.change(device(sim, hosts[1]), new Change().blocked(false));
        assertEquals("ok", sim.ping(hosts[1], address(hosts[0])));
        assertEquals("ok", sim.ping(hosts[0], address(hosts[1])));
    }

    @Test
    void aBlockedDeviceCannotSlipOutByChangingItsAddressAfterSending() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var router = sim.engine.router(at(0, 0, 0));
        var subnet = address(hosts[0]).value() & 0xFFFFFF00;
        var gateway = new Ip4(subnet + 1);
        var name = hosts[0].interfaces().getFirst().name();
        hosts[0].configureStatic(name, new Cidr(new Ip4(subnet + 50), 24), gateway, List.of());
        sim.tick(2);
        router.change(device(sim, hosts[0]), new Change().blocked(true));
        var inbox = hosts[1].datagramOpen(9000);
        var out = hosts[0].datagramOpen(9001);
        hosts[0].datagramSend(out.id(), address(hosts[1]), 9000, new byte[] { 1 });
        hosts[0].configureStatic(name, new Cidr(new Ip4(subnet + 51), 24), gateway, List.of());
        sim.tick(20);
        assertNull(hosts[1].datagramReceive(inbox.id()));
    }

    @Test
    void anAddressAStaticComputerUsesCannotBeReservedForAnother() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var other = sim.computer(7, -1, 0, 1);
        sim.addressed(other);
        var router = sim.engine.router(at(0, 0, 0));
        var subnet = address(hosts[0]).value() & 0xFFFFFF00;
        var fixed = new Ip4(subnet + 20);
        hosts[0].configureStatic(hosts[0].interfaces().getFirst().name(), new Cidr(fixed, 24), new Ip4(subnet + 1),
                List.of());
        sim.tick(2);
        Sim.expectCode("exists", () -> router.change(device(sim, other), new Change().address(fixed)));
        router.change(device(sim, hosts[0]), new Change().address(fixed)); // its own address
    }

    @Test
    void aReservedAddressTakenByHandLaterLeavesTheDeviceWithAnotherAddress() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var other = sim.computer(7, -1, 0, 1);
        sim.addressed(other);
        var router = sim.engine.router(at(0, 0, 0));
        var subnet = address(hosts[0]).value() & 0xFFFFFF00;
        var wanted = new Ip4(subnet + 20);
        router.change(device(sim, other), new Change().address(wanted));
        sim.until(() -> wanted.equals(address(other)), 400);
        var name = other.interfaces().getFirst().name();
        other.release(name);
        hosts[0].configureStatic(hosts[0].interfaces().getFirst().name(), new Cidr(wanted, 24), new Ip4(subnet + 1),
                List.of());
        sim.tick(2);
        other.configureDhcp(name);
        sim.until(() -> address(other) != null, 400);
        assertTrue(!wanted.equals(address(other)));
    }

    @Test
    void aReservationHoldsWhenAnotherRouterOnTheNetworkAlsoGivesAddresses() {
        for (int chosen = 0; chosen < 2; chosen++) {
            var sim = new Sim();
            sim.device(NodeKind.ROUTER, 0, 0, 0);
            sim.device(NodeKind.ROUTER, 10, 0, 0);
            sim.cable(Medium.COPPER, 1, 9, 0, 0);
            var host = sim.computer(1, 5, 0, 1);
            sim.addressed(host);
            var router = sim.engine.router(at(chosen * 10, 0, 0));
            var port = router.ports().stream().filter(p -> p.linked()).findFirst().orElseThrow();
            var wanted = new Ip4((port.config().address().address().value() & 0xFFFFFF00) + 77);
            var id = router.devices().stream().filter(d -> d.hostId() == host.id).findFirst().orElseThrow().id();
            router.change(id, new Change().address(wanted));
            sim.until(() -> wanted.equals(address(host)), 600);
        }
    }
}
