package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.core.router.Router;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Customer lines without a Network Terminal: a home router
 * whose internet side reaches an access router is a line, several houses share one provider cable, and a customer
 * gets nothing outside their own network.
 */
class LinesTest {
    private static final int NORTH = 2;

    /**
     * The provider: an access router at the origin with a server behind its west side and the street cable running
     * east along z=0. Closed: only houses with service get through.
     */
    private static final class Street {
        final Sim sim = new Sim();
        final Router access;
        final HostStack server;
        private int computers = 1;

        Street(boolean open) {
            sim.device(NodeKind.ROUTER, 0, 0, 0, Map.of("owner", "isp", "role", "access"));
            sim.device(NodeKind.SWITCH, -1, 0, 0, Map.of("owner", "isp"));
            server = computer("isp", -2, 0);
            sim.cable(Medium.COPPER, 1, 40, 0, 0);
            access = sim.engine.router(at(0, 0, 0));
            if (!open) access.setRules(new AccessRules(false, null, List.of()));
            sim.addressed(server);
        }

        HostStack computer(String owner, int x, int z) {
            int id = computers++;
            sim.device(NodeKind.NIC, x, 0, z, Map.of("owner", owner));
            sim.engine.attachNic(id, "eth0", at(x, 0, z));
            return sim.engine.host(id);
        }

        /** A home router beside the street at {@code x}, with a computer on a cable behind it. */
        HostStack house(String owner, int x) {
            sim.device(NodeKind.ROUTER, x, 0, 1, Map.of("owner", owner, "role", "home", "wan", "auto"));
            sim.cable(Medium.COPPER, x, x, 0, 2);
            var inside = computer(owner, x, 3);
            sim.addressed(inside);
            return inside;
        }

        Router router(int x) {
            return sim.engine.router(at(x, 0, 1));
        }

        String line(int x) {
            return "r:" + sim.engine.deviceId(at(x, 0, 1));
        }

        Ip4 lineAddress(int x) {
            var session = sim.engine.locked(() -> sim.engine.lines().byLine(line(x)));
            return session == null ? null : session.address();
        }

        void grant(String id, int x) {
            access.change(router(x).deviceId(), new Change().name(id).bytes(-1));
        }

        String ping(HostStack from, Ip4 to) {
            sim.tick(2);
            sim.events.clear();
            return sim.ping(from, to);
        }
    }

    @Test
    void severalHousesShareOneStreetCableAndEachIsItsOwnLine() {
        var street = new Street(true);
        var alice = street.house("alice", 10);
        var bob = street.house("bob", 20);
        assertNotNull(street.lineAddress(10));
        assertNotNull(street.lineAddress(20));
        assertNotEquals(street.lineAddress(10), street.lineAddress(20));
        assertEquals(NORTH, street.router(10).wan().port());
        assertEquals("active", street.router(10).wan().state());
        assertEquals("192.168.1.10", address(alice).toString());
        assertEquals("192.168.1.10", address(bob).toString());
        assertEquals("ok", street.ping(alice, address(street.server)));
        assertEquals("ok", street.ping(bob, address(street.server)));
        assertEquals(2, street.sim.engine.lines().sessions(street.access.deviceId()).size());
    }

    @Test
    void aClosedStreetNeedsServiceAndAFreshRouterIsAsUnpaidAsAnyNewLine() {
        var street = new Street(false);
        var alice = street.house("alice", 10);
        assertEquals("restricted", street.router(10).wan().state());
        assertEquals("restricted", street.ping(alice, address(street.server)));
        street.grant("alice", 10);
        assertEquals("active", street.router(10).wan().state());
        assertEquals("ok", street.ping(alice, address(street.server)));

        street.sim.engine.remove(at(10, 0, 1));
        street.sim.device(NodeKind.ROUTER, 10, 0, 1, Map.of("owner", "alice", "role", "home", "wan", "auto"));
        street.sim.tick(40);
        assertEquals("restricted", street.router(10).wan().state());
    }

    private static void limited(Street street, int x, long rate, long bytes) {
        var change = new Change().down(rate).up(rate).bytes(bytes == 0 ? -1 : bytes);
        street.access.change(street.router(x).deviceId(), change);
    }

    @Test
    void aLimitSetOnALineHoldsOnAnOpenStreet() {
        var street = new Street(true);
        var alice = street.house("alice", 10);
        var bob = street.house("bob", 20);
        var carol = street.house("carol", 30);
        limited(street, 10, 0, 100_000);
        limited(street, 20, 0, 1);
        assertEquals("ok", street.ping(alice, address(street.server)));
        var use = street.access.record(street.router(10).deviceId());
        assertTrue(use.usedUp() > 0 && use.bytes() < 100_000, use.toString());
        // Bob's one byte goes with his first packet; after that he is cut off, and a house without service is not.
        street.ping(bob, address(street.server));
        assertEquals("restricted", street.ping(bob, address(street.server)));
        assertEquals("restricted", street.router(20).wan().state());
        assertEquals("ok", street.ping(carol, address(street.server)));
        street.access.change(street.router(20).deviceId(), new Change().noService());
        assertEquals("ok", street.ping(bob, address(street.server)));
    }

    @Test
    void aSetSpeedHoldsOnAnOpenStreet() {
        var street = new Street(true);
        var alice = street.house("alice", 10);
        int listener = street.server.listen(80, 8);
        int fast = download(street, alice, listener);
        limited(street, 10, 10_000, 0);
        int slow = download(street, alice, listener);
        // A service holds a burst of 65,536 bytes; the rest of the 150,000 goes at 10,000 a second.
        assertTrue(slow > fast + 100, fast + " " + slow);
    }

    /** Ticks until {@code to} has 150,000 bytes from the server. */
    private static int download(Street street, HostStack to, int listener) {
        var sim = street.sim;
        int out = to.connect(address(street.server), 80);
        var accepted = new HostStack.Accepted[1];
        sim.until(() -> (accepted[0] = street.server.accept(listener)) != null, 400);
        var data = new byte[150_000];
        int[] sent = { 0 };
        int[] got = { 0 };
        return sim.until(() -> {
            if (sent[0] < data.length) {
                sent[0] += street.server.send(accepted[0].id(),
                        Arrays.copyOfRange(data, sent[0], Math.min(data.length, sent[0] + 16_384)));
            }
            var part = to.receive(out, 65_536);
            if (part != null) got[0] += part.length;
            return got[0] >= data.length;
        }, 2000);
    }

    @Test
    void aProviderBlocksALineByItsHomeRouter() {
        var street = new Street(true);
        var alice = street.house("alice", 10);
        assertEquals("ok", street.ping(alice, address(street.server)));
        street.access.change(street.router(10).deviceId(), new Change().blocked(true));
        assertEquals("firewall", street.ping(alice, address(street.server)), "told, not left to time out");
        assertTrue(alice.interfaces().getFirst().restricted(), "and the computer knows it has no service");
        street.access.change(street.router(10).deviceId(), new Change().blocked(false));
        assertEquals("ok", street.ping(alice, address(street.server)));
    }

    @Test
    void aSecondCableToTheStreetNeverJoinsTheHouseToIt() {
        var street = new Street(true);
        var alice = street.house("alice", 10);
        // A second cable from another side of the router to the street.
        street.sim.cable(Medium.COPPER, 11, 11, 0, 1);
        street.sim.tick(100);
        var outsider = street.computer("mallory", 30, 1);
        street.sim.addressed(outsider);
        assertTrue(address(outsider).toString().startsWith("10."), "the street got " + address(outsider));
        assertNull(street.sim.engine.lines().find(street.access.deviceId(), "192.168.1.1"));
        assertNotEquals("ok", street.ping(outsider, address(alice)));
    }

    @Test
    void aHouseDoesNotJoinTheStreetWhileTheProviderIsGone() {
        var street = new Street(true);
        street.house("alice", 10);
        street.house("bob", 20);
        street.sim.engine.remove(at(0, 0, 0));
        street.sim.tick(5);
        assertEquals(NORTH, street.router(10).wan().port());
        var outsider = street.computer("mallory", 30, 1);
        street.sim.tick(200);
        assertNull(address(outsider), "a house hands out addresses to the street");
    }

    @Test
    void anotherOwnersRoutersOnTheStreetGiveTheProviderNothing() {
        var street = new Street(true);
        var alice = street.house("alice", 10);
        var routes = street.access.routes().size();
        // A routed router of somebody else on the street, with a network of its own behind it.
        street.sim.device(NodeKind.ROUTER, 30, 0, 1, Map.of("owner", "mallory", "role", "routed"));
        street.sim.cable(Medium.COPPER, 30, 30, 0, 2);
        var behind = street.computer("mallory", 30, 3);
        street.sim.tick(200);
        assertEquals(routes, street.access.routes().size(), street.access.routes().toString());
        assertEquals("ok", street.ping(alice, address(street.server)));
        // Its own computer may live on behind it, but reaches nothing of the provider.
        if (address(behind) != null) assertNotEquals("ok", street.ping(behind, address(street.server)));
        // It serves no address to the street: each newcomer gets the provider's.
        var newcomer = street.computer("carol", 33, 1);
        street.sim.addressed(newcomer);
        assertEquals(address(street.server).value() >>> 16, address(newcomer).value() >>> 16);
        assertEquals("ok", street.ping(newcomer, address(street.server)));
    }

    @Test
    void theOwnersOwnAndTrustedRoutersStillRouteOnTheStreet() {
        var street = new Street(true);
        street.sim.device(NodeKind.ROUTER, 30, 0, 1, Map.of("owner", "friend", "role", "routed"));
        street.sim.cable(Medium.COPPER, 30, 30, 0, 2);
        var behind = street.computer("friend", 30, 3);
        street.sim.addressed(behind);
        assertNotEquals("ok", street.ping(behind, address(street.server)));
        var friend = street.sim.engine.router(at(30, 0, 1));
        street.access.trust(friend.deviceId(), true);
        friend.trust(street.access.deviceId(), true);
        assertEquals("ok", street.ping(behind, address(street.server)));
    }

    @Test
    void anotherAccessRouterOnTheStreetTakesNoCustomers() {
        var street = new Street(false);
        street.house("alice", 10);
        street.grant("alice", 10);
        street.sim.device(NodeKind.ROUTER, 30, 0, 1, Map.of("owner", "mallory", "role", "access"));
        street.sim.tick(5);
        var bob = street.house("bob", 20);
        assertEquals(2, street.sim.engine.lines().sessions(street.access.deviceId()).size());
        var thief = street.sim.engine.router(at(30, 0, 1));
        assertEquals(0, street.sim.engine.lines().sessions(thief.deviceId()).size());
        assertEquals("restricted", street.ping(bob, address(street.server)));
    }

    @Test
    void aStrangerCannotTakeALinesAddressOrAReservation() {
        var street = new Street(true);
        var alice = street.house("alice", 10);
        var taken = street.lineAddress(10);
        street.sim.engine.remove(at(10, 0, 1));
        var wanted = new Ip4((taken.value() & 0xFFFFFF00) + 90);
        var mallory = street.computer("mallory", 30, 1);
        mallory.configureStatic("eth0", new Cidr(wanted, 24), null, List.of());
        street.sim.tick(5);
        // Reserved for the next router, which the squatter must not get in the way of.
        street.sim.device(NodeKind.ROUTER, 10, 0, 1, Map.of("owner", "alice", "role", "home", "wan", "auto"));
        street.access.change(street.router(10).deviceId(), new Change().address(wanted));
        street.sim.tick(40);
        assertEquals(wanted, street.lineAddress(10));
        assertEquals("address_conflict", mallory.interfaces().getFirst().reason());
        assertEquals("ok", street.ping(alice, address(street.server)));
    }

    @Test
    void aStrangerSendsWithNoAddressButItsOwn() {
        var street = new Street(true);
        var mallory = street.computer("mallory", 30, 1);
        street.sim.addressed(mallory);
        assertEquals("ok", street.ping(mallory, address(street.server)));
        var own = address(mallory);
        var gateway = new Ip4((own.value() & 0xFFFFFF00) + 1);
        // An address the provider keeps for somebody who is away is not there to be taken.
        var kept = new Ip4((own.value() & 0xFFFFFF00) + 91);
        var away = street.sim.engine.newDeviceId();
        street.access.change(away, new Change().address(kept));
        mallory.configureStatic("eth0", new Cidr(kept, 24), gateway, List.of());
        street.sim.tick(5);
        assertNotEquals("ok", street.ping(mallory, address(street.server)));
        assertEquals("address_conflict", mallory.interfaces().getFirst().reason());
    }

    @Test
    void aNeighbourCannotReachIntoAHouseFromTheStreet() {
        var street = new Street(true);
        var alice = street.house("alice", 10);
        var mallory = street.computer("mallory", 30, 1);
        street.sim.addressed(mallory);
        var own = address(mallory);
        mallory.configureStatic("eth0", new Cidr(own, 24), street.lineAddress(10), List.of());
        street.sim.tick(5);
        assertNotEquals("ok", street.ping(mallory, address(alice)));
    }

    @Test
    void theProvidersOwnComputerNeedsNoServiceButARecordMadeForItHolds() {
        var street = new Street(true);
        var own = street.computer("isp", -1, 1);
        var customer = street.computer("carol", 33, 1);
        street.sim.addressed(own, customer);
        street.access.setRules(new AccessRules(false, null, List.of()));
        street.access.change(customer.interfaces().getFirst().deviceId(), new Change().bytes(-1));
        assertEquals("ok", street.ping(own, address(customer)), "no record, on a closed router");
        assertEquals(dev.trunkline.core.service.CustomerBook.State.OPEN,
                street.access.status(own.interfaces().getFirst().deviceId()), "not listed as kept out");
        var stranger = street.computer("dave", 34, 1);
        street.sim.addressed(stranger);
        assertEquals(dev.trunkline.core.service.CustomerBook.State.CLOSED,
                street.access.status(stranger.interfaces().getFirst().deviceId()));
        street.access.change(own.interfaces().getFirst().deviceId(), new Change().bytes(0));
        assertEquals("restricted", street.ping(own, address(customer)));
    }

    @Test
    void theHomePasswordGivesTheHomeSideAndTheDevicePasswordEverything() {
        var street = new Street(true);
        street.house("alice", 10);
        var pos = at(10, 0, 1);
        var engine = street.sim.engine;
        engine.setDevicePassword(pos, bytes("provider"));
        engine.put(dev.trunkline.core.graph.NodeSpec.device(pos, NodeKind.ROUTER,
                Map.of("owner", "isp", "role", "home", "wan", "auto", "managed", "true")));
        engine.setHomePassword(pos, bytes("home"));
        assertTrue(engine.managed(pos) && engine.removalProtected(pos));
        assertTrue(engine.unlockDevice(1, pos, bytes("home")));
        assertTrue(engine.isHomeUnlocked(1, pos));
        assertFalse(engine.isUnlocked(1, pos), "the home password must not give management");
        assertTrue(engine.unlockDevice(2, pos, bytes("provider")));
        assertTrue(engine.isUnlocked(2, pos));
        for (int i = 0; i < 5; i++) assertFalse(engine.unlockDevice(3, pos, bytes("guess" + i)));
        Sim.expectCode("rate_limited", () -> engine.unlockDevice(3, pos, bytes("home")));
        engine.setHomePassword(pos, bytes("changed"));
        assertFalse(engine.isHomeUnlocked(1, pos), "a new password ends the old unlocks");

        var again = NetEngine.load(new NetLimits(), 5, street.sim::record, engine.save());
        assertTrue(again.checkHomePassword(pos, bytes("changed")));
        assertTrue(again.managed(pos) && again.removalProtected(pos));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
    @Test
    void aComputerInAnUnpaidHouseIsToldWhereToSignUp() {
        var street = new Street(false);
        street.access.setRules(new AccessRules(false, "https://10.0.0.9/", List.of()));
        var alice = street.house("alice", 10);
        street.sim.tick(5);
        var unpaid = alice.interfaces().getFirst();
        assertTrue(unpaid.restricted(), "the house has no service: " + unpaid);
        assertEquals("https://10.0.0.9/", unpaid.portal());
        street.grant("alice", 10);
        street.sim.tick(5);
        assertFalse(alice.interfaces().getFirst().restricted(), "served");
    }

}
