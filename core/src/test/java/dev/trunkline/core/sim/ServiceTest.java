package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.router.Router;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.core.service.CustomerBook.Kind;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Service on a router: the record of a device. The customer is on router A; the far computers are behind router B. */
class ServiceTest {
    private static final long NOON = 1_700_000_000_000L;

    private static final class World {
        final Sim sim = new Sim();
        final HostStack customer;
        final HostStack shop;
        final Router router;
        final DeviceId device;
        long time = NOON;

        World() {
            var hosts = sim.twoRouters();
            customer = hosts[0];
            shop = hosts[1];
            router = sim.engine.router(at(0, 0, 0));
            sim.engine.setWallClock(() -> time);
            device = router.deviceAt(address(customer));
        }

        void close(String... free) {
            router.setRules(new AccessRules(false, "https://isp.craft/buy",
                    Arrays.stream(free).map(f -> Cidr.parse(f)).toList()));
            sim.tick(30);
        }

        String ping() {
            return sim.ping(customer, address(shop));
        }

        CustomerBook.Record record() {
            return router.record(device);
        }

        void service(Change change) {
            router.change(device, change);
        }
    }

    private static Ip4 gateway(HostStack host) {
        return host.interfaces().getFirst().gateway();
    }

    @Test
    void aComputerIsToldWhichLimitHoldsItAndHowFast() {
        var w = new World();
        assertNull(w.customer.interfaces().getFirst().serving(), "nothing is kept of it on an open router");
        w.close();
        assertEquals("closed", w.customer.interfaces().getFirst().serving().state());
        w.service(new Change().down(8000).up(4000).bytes(1000).ends(NOON + 60_000));
        var serving = w.customer.interfaces().getFirst().serving();
        assertEquals("active", serving.state());
        assertEquals(8000, serving.down());
        assertEquals(4000, serving.up());
        w.service(new Change().bytes(0));
        assertEquals("used_up", w.customer.interfaces().getFirst().serving().state());
        w.service(new Change().bytes(1000));
        w.time = NOON + 61_000;
        assertEquals("ended", w.customer.interfaces().getFirst().serving().state());
        w.service(new Change().blocked(true));
        assertEquals("blocked", w.customer.interfaces().getFirst().serving().state());
        assertNull(w.shop.interfaces().getFirst().serving(), "another computer is told nothing of it");
    }

    @Test
    void forwardedTrafficIsCountedPerDeviceAndLocalTrafficIsNot() {
        var w = new World();
        assertNull(w.router.deviceAt(address(w.shop)), "not on one of this router's networks");
        var neighbour = w.sim.computer(7, -1, 0, 1);
        w.sim.addressed(neighbour);
        assertEquals("ok", w.sim.ping(w.customer, address(neighbour)));
        assertEquals("ok", w.sim.ping(w.customer, gateway(w.customer)));
        assertNull(w.record(), "traffic inside one network and to the router is not metered");

        assertEquals("ok", w.ping());
        var used = w.record();
        assertTrue(used.usedUp() > 0 && used.usedDown() > 0, used.toString());
        assertTrue(w.router.records().isEmpty(), "counting use makes no record somebody set");
        var far = w.sim.engine.router(at(10, 0, 0));
        assertTrue(far.record(far.deviceAt(address(w.shop))).usedDown() > 0);
        assertNull(far.record(w.device), "the far computer is not attached to this router");
    }

    @Test
    void aClosedNetworkReachesOnlyTheFreeAddressesUntilThereIsService() {
        var w = new World();
        assertNull(w.customer.interfaces().getFirst().portal());
        assertEquals("ok", w.ping());

        w.close();
        var info = w.customer.interfaces().getFirst();
        assertEquals("https://isp.craft/buy", info.portal(), "the lease was renewed with the portal");
        assertTrue(info.restricted());
        assertEquals("restricted", w.ping());
        assertEquals("ok", w.sim.ping(w.customer, gateway(w.customer)), "the router and its DHCP stay reachable");
        var checks = w.sim.engine.diagnose(w.customer.id, address(w.shop), 0);
        assertTrue(checks.stream().anyMatch(c -> !c.ok() && c.detail().contains("restricted")), checks.toString());
        w.customer.release("eth0");
        w.sim.tick(40);
        w.customer.renew("eth0");
        w.sim.addressed(w.customer);

        w.close(address(w.shop).toString() + "/32");
        assertEquals("ok", w.ping(), "a free address");
        w.close();
        w.service(new Change().name("Day pass").ends(NOON + 1000));
        assertEquals("ok", w.ping());
        assertFalse(w.customer.interfaces().getFirst().restricted());
        w.time = NOON + 1000;
        assertEquals("restricted", w.ping(), "out of date");
        assertTrue(w.customer.interfaces().getFirst().restricted());
        assertEquals(CustomerBook.State.ENDED, w.router.status(w.device), "an ended service is still listed");
        assertEquals(1, w.router.records().size());
        assertTrue(w.router.forget(w.device));
        assertTrue(w.router.records().isEmpty());

        w.router.setRules(AccessRules.OPEN);
        w.sim.tick(30);
        assertNull(w.customer.interfaces().getFirst().portal());
        assertEquals("ok", w.ping());
    }

    @Test
    void aCustomersOwnRouterDoesNotGetPastAClosedOne() {
        var w = new World();
        // The customer's router, plugged into router A, with a computer behind it.
        for (int z = 1; z < 10; z++) w.sim.engine.put(NodeSpec.cable(at(0, 0, z), Medium.COPPER));
        w.sim.device(NodeKind.ROUTER, 0, 0, 10);
        w.sim.device(NodeKind.SWITCH, 0, 0, 11);
        var behind = w.sim.computer(3, 0, 0, 12);
        w.sim.addressed(behind);
        w.sim.tick(30);
        assertEquals("ok", w.sim.ping(behind, address(w.shop)));

        w.close();
        w.service(new Change().bytes(-1));
        assertEquals("ok", w.ping(), "a customer of this router with service");
        assertEquals("restricted", w.sim.ping(behind, address(w.shop)));
        assertFalse("ok".equals(w.sim.ping(w.shop, address(behind))), "nor inwards");
        var checks = w.sim.engine.diagnose(behind.id, address(w.shop), 0);
        assertTrue(checks.stream().anyMatch(c -> !c.ok() && c.detail().contains("restricted")), checks.toString());
    }

    @Test
    void theDataRunsOutAndFreeAddressesDoNotUseIt() {
        var w = new World();
        w.close(address(w.shop).toString() + "/32");
        w.service(new Change().bytes(240));
        assertEquals("ok", w.ping());
        assertEquals(240, w.record().bytes(), "free traffic costs nothing");
        w.close();
        // A ping and its answer are 40 bytes each.
        for (int i = 0; i < 3; i++) assertEquals("ok", w.ping());
        assertEquals(0, w.record().bytes());
        assertEquals("restricted", w.ping());
        assertEquals(CustomerBook.State.USED_UP, w.router.status(w.device));
    }

    @Test
    void serviceWhichWasSetHoldsOnTheOpenNetworkToo() {
        var w = new World();
        w.service(new Change().bytes(50));
        assertEquals("ok", w.ping());
        assertEquals(0, w.record().bytes());
        assertEquals("restricted", w.ping(), "a limit which was set holds where the others get through");
        w.service(new Change().noService());
        assertEquals("ok", w.ping(), "without service the open network lets it through");
    }

    @Test
    void aStreamWithoutServiceFailsAtOnce() {
        var w = new World();
        w.close();
        w.shop.listen(80, 4);
        int sid = w.customer.connect(address(w.shop), 80);
        w.sim.until(() -> !w.sim.events(w.customer.id, "trunkline_closed").isEmpty(), 60);
        assertEquals("restricted", w.sim.events(w.customer.id, "trunkline_closed").getFirst().args().get(1));
    }

    @Test
    void theFreeListCannotBeUsedByPretendingToBeAFreeAddress() {
        var w = new World();
        var far = address(w.shop);
        w.close(far.toString() + "/32");
        var liar = w.sim.computer(7, -1, 0, 1);
        // A wide prefix lets it use the router while claiming an address from the other side.
        liar.configureStatic("eth0", new Cidr(far, 8), gateway(w.customer), List.of());
        w.sim.tick(20);
        var target = w.sim.computer(8, 11, 0, 1);
        w.sim.addressed(target);
        int other = target.datagramOpen(9).id();
        int out = liar.datagramOpen(0).id();
        liar.datagramSend(out, address(target), 9, new byte[] { 1 });
        w.sim.tick(40);
        assertNull(target.datagramReceive(other), "a free source address which does not belong on that side");
    }

    @Test
    void aRateLimitSlowsAStreamWithoutBreakingIt() {
        var w = new World();
        var shop = w.shop;
        var customer = w.customer;
        int listener = shop.listen(80, 4);
        int out = customer.connect(address(shop), 80);
        var accepted = new HostStack.Accepted[1];
        w.sim.until(() -> (accepted[0] = shop.accept(listener)) != null, 400);
        w.service(new Change().name("Slow").down(10_000).up(10_000));
        var data = new byte[110_000];
        new Random(1).nextBytes(data);
        var received = new ByteArrayOutputStream();
        int[] sent = { 0 };
        int ticks = w.sim.until(() -> {
            if (sent[0] < data.length) {
                sent[0] += customer.send(out, Arrays.copyOfRange(data, sent[0], Math.min(data.length, sent[0] + 8192)));
            }
            var part = shop.receive(accepted[0].id(), 65_536);
            if (part != null) received.writeBytes(part);
            return received.size() >= data.length;
        }, 2000);
        assertArrayEquals(data, received.toByteArray());
        // A burst of 65,536 bytes passes at once; the other 44 kB take at least four seconds.
        assertTrue(ticks >= 70, "took " + ticks + " ticks");
        assertTrue(ticks < 400, "took " + ticks + " ticks");
    }

    @Test
    void onlyTheKindsOfTheServiceArePassed() {
        var w = new World();
        w.service(new Change().allow(java.util.EnumSet.of(Kind.VOICE, Kind.TEXT)));
        assertEquals("restricted", w.ping(), "no data, also where devices without service get through");
        assertEquals(CustomerBook.State.ACTIVE, w.router.status(w.device));
        w.service(new Change().allow(java.util.EnumSet.allOf(Kind.class)));
        assertEquals("ok", w.ping());
    }

    @Test
    void recordsUseRulesAndReceiptsSurviveARestart() {
        var w = new World();
        assertEquals("ok", w.ping());
        w.router.setRules(new AccessRules(false, "https://isp.craft/buy", List.of(Cidr.parse("10.9.0.0/16"))));
        var sold = new Change().name("Gold").down(5000).addBytes(1_000_000).ends(NOON + 86_400_000);
        w.router.change(w.device, sold, new CustomerBook.Options("order-1", -1));
        var before = w.record();

        var next = new Sim();
        next.engine = NetEngine.load(new NetLimits(), 3, next::record, w.sim.engine.save());
        next.engine.setWallClock(() -> NOON);
        var loaded = next.engine.router(at(0, 0, 0));
        assertEquals(before, loaded.record(w.device));
        assertEquals(w.router.rules(), loaded.rules());
        assertTrue(loaded.change(w.device, sold, new CustomerBook.Options("order-1", -1)).repeated());
        assertEquals(1_000_000, loaded.record(w.device).bytes(), "not added twice");
    }

    @Test
    void nonsenseIsRefused() {
        var w = new World();
        assertThrows(NetException.class, () -> w.service(new Change().down(5)));
        assertThrows(NetException.class, () -> w.service(new Change().bytes(-2)));
        assertThrows(NetException.class, () -> w.service(new Change().name("x".repeat(33))));
        assertThrows(NetException.class, () -> w.service(new Change().addBytes(5)));
        assertThrows(NetException.class, () -> w.service(new Change().name("Till").address(Ip4.parse("8.8.8.8"))));
        assertThrows(NetException.class, () -> w.service(new Change().name("Till").approved(true)));
        assertNull(w.router.record(w.device), "nothing of a refused change stays");
        assertThrows(NetException.class, () -> new AccessRules(false, "http://isp.craft", List.of()));
        assertThrows(NetException.class, () -> new AccessRules(false, "https://a b", List.of()));
        assertThrows(NetException.class, () -> new AccessRules(false, null,
                java.util.stream.IntStream.range(0, 17).mapToObj(i -> Cidr.parse("10.0.0." + i + "/32")).toList()));
        assertEquals(AccessRules.OPEN, new AccessRules(true, "https://x.craft", List.of(Cidr.parse("10.0.0.0/8"))));
    }
}
