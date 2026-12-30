package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.router.PortConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The gaps in who controls what. */
class GapsTest {
    private static final int EAST = 5;

    /** An access router of {@code isp} at x=0 with a street cable running east. */
    private static Sim street() {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0, Map.of("owner", "isp", "role", "access"));
        sim.cable(Medium.COPPER, 1, 40, 0, 0);
        sim.tick(2);
        return sim;
    }

    private static void access(Sim sim, String owner, int x) {
        sim.device(NodeKind.ROUTER, x, 0, 1, Map.of("owner", owner, "role", "access"));
        sim.tick(2);
    }

    private static HostStack computer(Sim sim, int id, String owner, int x, int z) {
        sim.device(NodeKind.NIC, x, 0, z, Map.of("owner", owner));
        sim.engine.attachNic(id, "eth0", at(x, 0, z));
        return sim.engine.host(id);
    }

    /** The network of the gateway the computer was given: whose router answered. */
    private static boolean servedBy(Sim sim, HostStack host, int x, int z) {
        sim.addressed(host);
        var router = sim.engine.router(at(x, 0, z));
        var gateway = host.interfaces().getFirst().gateway();
        for (var status : router.ports()) {
            var config = status.config();
            if (config.address() != null && config.address().address().equals(gateway)) return true;
        }
        return false;
    }

    @Test
    void aLaterProviderCannotTakeACableWithNoCustomers() {
        var sim = street();
        access(sim, "mallory", 30);
        var mallory = sim.engine.router(at(30, 0, 1));
        // Reservations of made up devices count like customers.
        var theirs = mallory.ports().get(2).config().address();
        for (int i = 1; i <= 3; i++) {
            mallory.change(new dev.trunkline.core.addr.DeviceId(1000 + i), new Change().address(new Ip4(theirs.address().value() + i)));
        }
        sim.tick(5);
        assertTrue(servedBy(sim, computer(sim, 1, "carol", 20, 1), 0, 0), "the newcomer serves the cable");
    }

    @Test
    void aProviderWithItsPortOffKeepsTheCable() {
        var sim = street();
        access(sim, "mallory", 30);
        var isp = sim.engine.router(at(0, 0, 0));
        var port = isp.ports().get(EAST).config();
        isp.setPort(EAST, new PortConfig(port.address(), port.auto(), port.dhcp(), port.rangeStart(), port.rangeEnd(),
                port.dns(), false));
        var carol = computer(sim, 1, "carol", 20, 1);
        sim.tick(200);
        assertEquals(null, address(carol), "somebody else gives addresses on the provider's cable");
    }

    @Test
    void theFirstProviderKeepsTheCableAfterARestartAndTheNextTakesItWhenItGoes() {
        var sim = street();
        access(sim, "mallory", 30);
        sim.engine = NetEngine.load(new dev.trunkline.core.engine.NetLimits(), 3, sim::record, sim.engine.save());
        sim.tick = 0;
        sim.tick(5);
        assertTrue(servedBy(sim, computer(sim, 1, "carol", 20, 1), 0, 0));
        sim.engine.remove(at(0, 0, 0));
        sim.tick(5);
        assertTrue(servedBy(sim, computer(sim, 2, "dave", 22, 1), 30, 1), "nobody took over");
    }

    @Test
    void aBlockFollowsTheCustomerToAnotherRouter() {
        var street = street();
        var server = computer(street, 1, "isp", -2, 0);
        street.device(NodeKind.SWITCH, -1, 0, 0, Map.of("owner", "isp"));
        var inside = house(street, 2, "alice", 10);
        street.addressed(server);
        var access = street.engine.router(at(0, 0, 0));
        assertEquals("ok", ping(street, inside, address(server)));
        access.change(street.engine.router(at(10, 0, 1)).deviceId(), new Change().blocked(true));
        assertNotEquals("ok", ping(street, inside, address(server)));
        street.engine.remove(at(10, 0, 1));
        street.device(NodeKind.ROUTER, 10, 0, 1, Map.of("owner", "alice", "role", "home", "wan", "auto"));
        street.tick(60);
        assertNotEquals("ok", ping(street, inside, address(server)), "a new router gets around the block");
        var second = house(street, 3, "alice", 14);
        assertNotEquals("ok", ping(street, second, address(server)), "a second router gets around the block");
        var bob = house(street, 4, "bob", 18);
        assertEquals("ok", ping(street, bob, address(server)), "somebody else is a new customer");
        access.change(street.engine.router(at(10, 0, 1)).deviceId(), new Change().blocked(false));
        assertEquals("ok", ping(street, inside, address(server)), "restored");
        assertEquals("ok", ping(street, second, address(server)), "restored");
    }

    private static HostStack house(Sim sim, int id, String owner, int x) {
        sim.device(NodeKind.ROUTER, x, 0, 1, Map.of("owner", owner, "role", "home", "wan", "auto"));
        sim.cable(Medium.COPPER, x, x, 0, 2);
        var inside = computer(sim, id, owner, x, 3);
        sim.addressed(inside);
        return inside;
    }

    private static String ping(Sim sim, HostStack from, Ip4 to) {
        sim.tick(2);
        sim.events.clear();
        return sim.ping(from, to);
    }

    @Test
    void twoRoutersGivingOutAddressesAreToldAboutAndTheWarningEnds() throws Exception {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0, Map.of("owner", "alice", "role", "home", "wan", "auto"));
        sim.cable(Medium.COPPER, 1, 9, 0, 0);
        var seen = new ArrayList<String>();
        try (var watching = sim.engine.observeDevices(notice -> seen.add(notice.what()))) {
            sim.device(NodeKind.ROUTER, 10, 0, 0, Map.of("owner", "alice", "role", "home", "wan", "auto"));
            sim.tick(5);
            assertTrue(seen.contains("two_dhcp"), "no warning: " + seen);
            // Both are told of the other; they are one owner's, so by name and place.
            var first = sim.engine.secondAddressGiver(at(0, 0, 0));
            var second = sim.engine.secondAddressGiver(at(10, 0, 0));
            assertEquals(at(10, 0, 0), first.other());
            assertEquals(at(0, 0, 0), second.other());
            assertTrue(first.sameOwner() && second.sameOwner());
            sim.engine.remove(at(10, 0, 0));
            sim.tick(5);
            assertTrue(seen.contains("two_dhcp_ended"), "it stayed: " + seen);
        }
    }

    @Test
    void aStrangersTapReadsNothingOnAProtectedCable() {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0, Map.of("owner", "isp", "role", "access", "keep", "true"));
        sim.cable(Medium.COPPER, 1, 9, 0, 0);
        for (int x = 1; x <= 9; x++) sim.engine.setCableOwner(at(x, 0, 0), "isp");
        var one = computer(sim, 1, "isp", 3, 1);
        var two = computer(sim, 2, "isp", 5, 1);
        sim.addressed(one, two);
        // Both were there before the cable was protected, the second on a cable of its owner's own.
        sim.device(NodeKind.TAP, 7, 0, -1, Map.of("owner", "mallory"));
        sim.device(NodeKind.TAP, 8, 0, -1, Map.of("owner", "isp"));
        var stolen = new ArrayList<Object>();
        var own = new ArrayList<Object>();
        sim.engine.tap(at(7, 0, -1), stolen::add);
        sim.engine.tap(at(8, 0, -1), own::add);
        assertEquals("ok", ping(sim, one, address(two)));
        sim.tick(2);
        assertTrue(!own.isEmpty(), "the owner's tap reads");
        assertEquals(List.of(), stolen, "a stranger's tap reads");
        // Without the protection it is a cable like any other.
        sim.device(NodeKind.ROUTER, 0, 0, 0, Map.of("owner", "isp", "role", "access"));
        assertEquals("ok", ping(sim, one, address(two)));
        sim.tick(2);
        assertTrue(!stolen.isEmpty(), "an unprotected cable can be tapped");
    }

    @Test
    void routersOfDifferentOwnersBothGiveOutAddressesAndNeitherIsNamed() {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0, Map.of("owner", "alice", "role", "home", "wan", "auto"));
        sim.cable(Medium.COPPER, 1, 9, 0, 0);
        sim.device(NodeKind.ROUTER, 10, 0, 0, Map.of("owner", "bob", "role", "home", "wan", "auto"));
        sim.tick(2);
        var one = sim.engine.secondAddressGiver(at(0, 0, 0));
        assertTrue(one != null && !one.sameOwner(), String.valueOf(one));
        var host = computer(sim, 1, "alice", 3, 1);
        sim.addressed(host);
        assertEquals("ok", ping(sim, host, Ip4.parse("192.168.1.1")));
    }

    @Test
    void aBlockStillFollowsThePlayerAfterARestart() {
        var sim = street();
        var server = computer(sim, 1, "isp", -2, 0);
        sim.device(NodeKind.SWITCH, -1, 0, 0, Map.of("owner", "isp"));
        var inside = house(sim, 2, "alice", 10);
        var second = house(sim, 3, "alice", 14);
        var other = house(sim, 4, "carol", 18);
        sim.addressed(server);
        var access = sim.engine.router(at(0, 0, 0));
        access.change(sim.engine.router(at(10, 0, 1)).deviceId(), new Change().blocked(true));
        sim.engine = NetEngine.load(new dev.trunkline.core.engine.NetLimits(), 3, sim::record, sim.engine.save());
        sim.engine.attachNic(1, "eth0", at(-2, 0, 0));
        sim.engine.attachNic(2, "eth0", at(10, 0, 3));
        sim.engine.attachNic(3, "eth0", at(14, 0, 3));
        sim.engine.attachNic(4, "eth0", at(18, 0, 3));
        sim.tick = 0;
        server = sim.engine.host(1);
        inside = sim.engine.host(2);
        second = sim.engine.host(3);
        other = sim.engine.host(4);
        sim.addressed(server, inside, second, other);
        assertNotEquals("ok", ping(sim, inside, address(server)), "the house stays blocked");
        assertNotEquals("ok", ping(sim, second, address(server)), "and so does the player's other one");
        assertEquals("ok", ping(sim, other, address(server)), "a neighbour is not");
        // The provider of before is still the one, whoever comes now.
        access(sim, "mallory", 30);
        assertTrue(servedBy(sim, computer(sim, 5, "carol", 22, 1), 0, 0));
    }

    @Test
    void cableOwnersAreSavedAndGoWithTheCable() {
        var sim = new Sim();
        var positions = List.of(at(1, -64, 2), at(-30_000_000, 319, 29_999_999), at(-1, 0, -1),
                new dev.trunkline.core.graph.NodePos("minecraft:the_nether", 7, 70, -7));
        for (var pos : positions) {
            sim.engine.put(dev.trunkline.core.graph.NodeSpec.cable(pos, Medium.COPPER));
            sim.engine.setCableOwner(pos, "isp");
        }
        sim.engine = NetEngine.load(new dev.trunkline.core.engine.NetLimits(), 3, sim::record, sim.engine.save());
        for (var pos : positions) assertEquals("isp", sim.engine.cableOwner(pos), pos.toString());
        sim.engine.remove(positions.get(1));
        assertEquals("", sim.engine.cableOwner(positions.get(1)));
    }
}
