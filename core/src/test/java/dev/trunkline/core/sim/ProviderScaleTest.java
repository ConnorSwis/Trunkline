package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.core.service.CustomerBook.Change;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A full router: 1024 records with names, 1000 of them blocked, the most reservations. */
class ProviderScaleTest {
    /** Generous: the machine builds other things meanwhile. A tick is 50 ms; what was measured is printed. */
    private static final long BOUND_MILLIS = 2_000;

    @Test
    void aFullRouterStaysQuick() {
        var sim = new Sim();
        var hosts = sim.twoRouters();
        var router = sim.engine.router(at(0, 0, 0));
        var customer = router.deviceAt(address(hosts[0]));
        long started = System.nanoTime();
        for (int i = 0; i < 1023; i++) {
            var change = new Change().name("customer " + i).bytes(-1);
            router.change(new DeviceId(10_000 + i), i < 1000 ? change.blocked(true) : change);
        }
        long filled = (System.nanoTime() - started) / 1_000_000;
        router.change(customer, new Change().name("here").bytes(-1));
        assertEquals(CustomerBook.MAX_RECORDS, router.records().size());
        assertEquals(1000, router.barred().size());
        sim.tick(1);

        // Sixty four paid renewals, a block and its lifting, and the tick which follows.
        var work = sim.engine.work();
        started = System.nanoTime();
        sim.engine.locked(() -> {
            for (int i = 0; i < 64; i++) {
                router.change(new DeviceId(10_000 + i), new Change().addSeconds(3600),
                        new CustomerBook.Options("renew-" + i, -1));
            }
            router.change(customer, new Change().blocked(true));
            router.change(customer, new Change().blocked(false));
            return null;
        });
        sim.tick(1);
        long busy = (System.nanoTime() - started) / 1_000_000;
        assertEquals(work.topologyBuilds(), sim.engine.work().topologyBuilds(), "a record rebuilds nothing");
        assertEquals(work.routeComputations(), sim.engine.work().routeComputations());

        started = System.nanoTime();
        for (int i = 0; i < 20; i++) assertEquals("ok", sim.ping(hosts[0], address(hosts[1])));
        long carried = (System.nanoTime() - started) / 1_000_000;

        router.change(customer, new Change().blocked(true));
        assertNotEquals("ok", sim.ping(hosts[0], address(hosts[1])), "a block applies at once");

        System.out.println("1024 records, 1000 blocked: filled in " + filled + " ms, 66 changes and a tick in " + busy
                + " ms, 20 pings in " + carried + " ms");
        assertTrue(busy < BOUND_MILLIS, busy + " ms");
        assertTrue(carried < BOUND_MILLIS, carried + " ms");
    }

    @Test
    void theMostReservationsCostNoAddressAnythingToSpeakOf() {
        var sim = new Sim();
        var hosts = sim.lan(20);
        var router = sim.engine.router(at(0, 0, 0));
        var port = router.ports().stream().filter(p -> p.linked()).findFirst().orElseThrow().port();
        router.setPort(port, new PortConfig(Cidr.parse("10.60.0.1/22"), false, true, Ip4.parse("10.60.0.2"),
                Ip4.parse("10.60.3.250"), List.of(), true));
        for (var host : hosts) host.renew("eth0");
        sim.until(() -> hosts.stream().allMatch(h -> address(h) != null
                && address(h).toString().startsWith("10.60.")), 1200);
        // The low end of the range is all reserved, so that every new address has to get past them.
        for (int i = 0; i < CustomerBook.MAX_RESERVATIONS; i++) {
            router.change(new DeviceId(20_000 + i), new Change().address(new Ip4(Ip4.parse("10.60.0.2").value() + i)));
        }
        for (var host : hosts) host.release("eth0");
        sim.tick(40);
        long started = System.nanoTime();
        for (var host : hosts) host.renew("eth0");
        sim.until(() -> hosts.stream().allMatch(h -> address(h) != null), 1200);
        long millis = (System.nanoTime() - started) / 1_000_000;
        System.out.println("256 reservations: 20 addresses given in " + millis + " ms");
        assertTrue(millis < BOUND_MILLIS, millis + " ms");
        for (var host : hosts) {
            assertTrue(address(host).value() >= Ip4.parse("10.60.0.2").value() + CustomerBook.MAX_RESERVATIONS,
                    address(host) + " is reserved for another");
        }
    }
}
