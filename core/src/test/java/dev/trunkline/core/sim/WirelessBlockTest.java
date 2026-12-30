package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.BlockList;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodeSpec;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Devices blocked at an access point: real effect on association, and kept in saved worlds. */
class WirelessBlockTest {
    private final Sim sim = new Sim();
    private DeviceId device;

    private void world() {
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        sim.device(NodeKind.ACCESS_POINT, 1, 0, 0, Map.of("ssid", "home"));
        device = sim.engine.newDeviceId();
        sim.engine.attachWireless(5, "wlan0", device, at(3, 0, 0));
        sim.addressed(sim.engine.host(5));
    }

    private void block(boolean blocked) {
        var old = sim.engine.node(at(1, 0, 0));
        var attributes = new LinkedHashMap<>(old.attributes());
        if (blocked) attributes.put(BlockList.ATTRIBUTE, BlockList.format(Map.of(device, "Old pocket")));
        else attributes.remove(BlockList.ATTRIBUTE);
        sim.engine.put(new NodeSpec(old.pos(), old.kind(), old.medium(), old.faceMask(), attributes));
        sim.tick(5);
    }

    @Test
    void aBlockedDeviceIsDisconnectedAndCannotJoinUntilUnblocked() {
        world();
        assertEquals(1, sim.engine.clients(at(1, 0, 0)).size());
        assertTrue(sim.engine.reachesRouter(at(1, 0, 0)));
        block(true);
        assertTrue(sim.engine.clients(at(1, 0, 0)).isEmpty(), "still associated");
        Sim.expectCode("denied", () -> sim.engine.host(5).join("wlan0", "home", ""));
        block(false);
        assertEquals(1, sim.engine.clients(at(1, 0, 0)).size());
    }

    @Test
    void theBlockListSurvivesSavingAndLoading() {
        world();
        block(true);
        var again = new Sim();
        again.engine = NetEngine.load(new NetLimits(), 3, again::record, sim.engine.save());
        var node = again.engine.node(at(1, 0, 0));
        assertEquals(Map.of(device, "Old pocket"), BlockList.parse(node.attribute(BlockList.ATTRIBUTE)));
        again.engine.attachWireless(5, "wlan0", device, at(3, 0, 0));
        again.tick(5);
        assertTrue(again.engine.clients(at(1, 0, 0)).isEmpty());
    }

    @Test
    void damagedListEntriesAreSkipped() {
        var good = new DeviceId(0x0200_0000_0001L);
        assertEquals(Map.of(good, "a b"), BlockList.parse("rubbish\n" + good + " a b\n\n"));
        assertTrue(BlockList.parse("").isEmpty());
    }
}
