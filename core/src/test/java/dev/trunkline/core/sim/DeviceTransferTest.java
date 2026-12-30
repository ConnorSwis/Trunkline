package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.BaseAccess;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.core.router.Suggestions;
import dev.trunkline.core.router.Transit;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A device block which is broken and placed elsewhere takes what was set up with it. */
class DeviceTransferTest {
    private static final NodePos HERE = at(0, 0, 0);
    private static final NodePos THERE = at(50, 0, 0);
    private static final Map<String, String> OWNER = Map.of("owner", "alice");
    private static final byte[] PASSWORD = "hunter22".getBytes(StandardCharsets.UTF_8);

    private static Sim with(NodeKind kind, Map<String, String> attributes) {
        var sim = new Sim();
        sim.device(kind, HERE.x(), HERE.y(), HERE.z(), attributes);
        return sim;
    }

    /** Breaks the device at {@code from} and places a new one of its kind at {@code to}. */
    private static void move(Sim sim, NodePos from, NodePos to) {
        var kind = sim.engine.node(from).kind();
        var kept = sim.engine.exportDevice(from);
        sim.engine.remove(from);
        sim.device(kind, to.x(), to.y(), to.z(), OWNER);
        sim.engine.importDevice(to, kept);
    }

    @Test
    void aRouterMeansTheSameElsewhereAndARequestIsNotAppliedTwice() {
        var sim = with(NodeKind.ROUTER, OWNER);
        sim.device(NodeKind.ROUTER, 10, 0, 0, OWNER);
        var engine = sim.engine;
        var other = engine.deviceId(at(10, 0, 0));
        var id = engine.deviceId(HERE);
        var client = new DeviceId(42);
        var router = engine.router(HERE);
        assertTrue(engine.keepsNothing(HERE, Map.of()), "a new router has nothing to keep");

        router.setName("home");
        router.setPortName(2, "shop");
        var sold = new Change().name("basic").addBytes(5_000);
        var request = new CustomerBook.Options("order-1", -1);
        router.change(client, sold, request);
        router.setRules(new AccessRules(false, null, List.of()));
        router.change(new DeviceId(7), new Change().blocked(true));
        engine.transit().offer(id, other, new Transit.Terms("wholesale", 0, 900, 0, List.of()));
        engine.transit().accept(other, id, true);
        engine.transit().setPolicy(id, Transit.Policy.AGREEMENTS);
        engine.preferences(id).set(other, 5, false);
        engine.suggestions().set(id, new Suggestions.Suggestion("home.craft", "", ""));
        engine.setDevicePassword(HERE, PASSWORD);
        assertFalse(engine.keepsNothing(HERE, Map.of()));

        move(sim, HERE, THERE);

        assertEquals(id, engine.deviceId(THERE), "the same hardware");
        var moved = engine.router(THERE);
        assertEquals("home", moved.name());
        assertEquals("shop", moved.portName(2));
        assertEquals("basic", moved.record(client).name());
        assertEquals(5_000, moved.record(client).bytes());
        assertFalse(moved.rules().open());
        assertTrue(moved.barred().contains(new DeviceId(7)));
        assertTrue(moved.change(client, sold, request).repeated(), "the retried request adds nothing");
        assertEquals(5_000, moved.record(client).bytes());
        var agreement = engine.transit().sold(id).getFirst();
        assertTrue(agreement.accepted() && agreement.terms().bytes() == 900, agreement.toString());
        assertEquals(Transit.Policy.AGREEMENTS, engine.transit().policy(id));
        assertEquals(5, engine.preferences(id).cost(other));
        assertEquals("home.craft", engine.suggestions().of(id).home());
        assertTrue(engine.unlockDevice(1, THERE, PASSWORD));
        assertFalse(engine.hasDevicePassword(HERE));
    }

    @Test
    void aBaseKeepsItsSettingsModeAndLeases() {
        var sim = with(NodeKind.TOWER, Map.of("owner", "alice", "channel", "north", "key", "secret"));
        var engine = sim.engine;
        engine.baseAccess().setMode(HERE, BaseAccess.Mode.CARRIERS);
        engine.baseAccess().setLease(HERE, "tel.craft", 0, 1_000, 0, true);

        move(sim, HERE, THERE);

        assertEquals("north", engine.node(THERE).attribute("channel"));
        assertEquals("secret", engine.node(THERE).attribute("key"));
        assertEquals("alice", engine.node(THERE).attribute("owner"));
        assertEquals(BaseAccess.Mode.CARRIERS, engine.baseAccess().mode(THERE));
        assertEquals(1_000, engine.baseAccess().leases(THERE).getFirst().allowance());
        assertTrue(engine.baseAccess().leases(HERE).isEmpty());
    }

    @Test
    void anUneditedAccessPointWhoseNameSomebodyChoseKeepsIt() {
        var defaults = Map.of("ssid", "net-1a2b");
        var sim = with(NodeKind.ACCESS_POINT, Map.of("owner", "alice", "ssid", "net-1a2b"));
        var engine = sim.engine;
        assertTrue(engine.keepsNothing(HERE, defaults), "a fresh one still stacks");

        var card = new DeviceId(42);
        engine.attachWireless(5, "wlan0", card, at(1, 0, 0));
        assertTrue(engine.keepsNothing(HERE, defaults), "a card which takes any network needs no name");
        engine.configureWireless(5, "wlan0", "net-1a2b", "");
        assertFalse(engine.keepsNothing(HERE, defaults));
        engine.detachNic(5, "wlan0");
        assertFalse(engine.keepsNothing(HERE, defaults), "remembered for a device which is away");

        move(sim, HERE, THERE);

        assertEquals("net-1a2b", engine.node(THERE).attribute("ssid"));
    }

    @Test
    void resetLeavesABlankDeviceWithItsOwnerAndId() {
        var sim = with(NodeKind.ROUTER, OWNER);
        var engine = sim.engine;
        var id = engine.deviceId(HERE);
        engine.router(HERE).setName("home");
        engine.setDevicePassword(HERE, PASSWORD);

        engine.resetDevice(HERE, Map.of());

        assertTrue(engine.keepsNothing(HERE, Map.of()));
        assertEquals("", engine.router(HERE).name());
        assertEquals(id, engine.deviceId(HERE));
        assertEquals("alice", engine.node(HERE).attribute("owner"));
    }

    @Test
    void anIdWhichAnotherBlockHasIsNotTakenTwice() {
        var sim = with(NodeKind.SWITCH, Map.of("owner", "alice", "name", "attic"));
        var engine = sim.engine;
        Tree kept = engine.exportDevice(HERE);
        sim.device(NodeKind.SWITCH, THERE.x(), THERE.y(), THERE.z(), OWNER);
        engine.importDevice(THERE, kept);

        assertEquals("attic", engine.node(THERE).attribute("name"));
        assertNotEquals(engine.deviceId(HERE), engine.deviceId(THERE));
    }
}
