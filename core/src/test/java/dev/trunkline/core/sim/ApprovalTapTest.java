package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static dev.trunkline.core.sim.Sim.expectCode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.tap.Tap;
import dev.trunkline.core.tap.TapPacket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What device approval, cable taps and device passwords must hold to. */
class ApprovalTapTest {
    @Test
    void anUnapprovedDeviceGetsNoAddressThroughARouter() {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        sim.cable(Medium.COPPER, 1, 4, 0, 0);
        var first = sim.computer(1, 1, 0, 1);
        sim.addressed(first);
        sim.engine.setApproval(at(0, 0, 0), true);
        var second = sim.computer(2, 2, 0, 1);
        sim.tick(200);
        assertNull(address(second));
        assertEquals(1, sim.engine.waiting(at(0, 0, 0)).size());
        var id = sim.engine.deviceId(at(2, 0, 1));
        sim.engine.approve(at(0, 0, 0), id);
        sim.addressed(second);
        assertEquals("ok", sim.ping(second, address(first)));

        sim.engine.refuse(at(0, 0, 0), id);
        sim.tick(5);
        assertNull(address(second), "the address goes with the approval");
    }

    @Test
    void anUnapprovedDeviceGetsNothingAcrossASwitch() {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        sim.cable(Medium.COPPER, 1, 1, 0, 0);
        sim.device(NodeKind.SWITCH, 2, 0, 0);
        sim.cable(Medium.COPPER, 3, 5, 0, 0);
        var first = sim.computer(1, 3, 0, 1);
        sim.addressed(first);
        sim.engine.setApproval(at(2, 0, 0), true);
        var second = sim.computer(2, 4, 0, 1);
        sim.tick(200);
        assertNull(address(second));
        sim.engine.approve(at(2, 0, 0), sim.engine.deviceId(at(4, 0, 1)));
        sim.addressed(second);
    }

    private static final class Capture {
        final List<TapPacket> packets = new ArrayList<>();
        Tap tap;
    }

    private static Capture tap(Sim sim, int x) {
        sim.device(NodeKind.TAP, x, 0, -1);
        var capture = new Capture();
        capture.tap = sim.engine.tap(at(x, 0, -1), capture.packets::add);
        return capture;
    }

    @Test
    void aTapCopiesStopsAndSeesNothingWhereARouterHoldsItBack() {
        var sim = new Sim();
        var hosts = sim.lan(2);
        var capture = tap(sim, 2);
        sim.tick(1);
        assertEquals("ok", sim.ping(hosts.get(0), address(hosts.get(1))));
        sim.tick(1);
        assertNotNull(capture.packets.stream().filter(p -> p.proto().equals("icmp")).findAny().orElse(null));

        // Traffic which never reaches the router is hidden from an unapproved tap just the same.
        sim.engine.setApproval(at(0, 0, 0), true);
        var tapId = sim.engine.deviceId(at(2, 0, -1));
        sim.engine.refuse(at(0, 0, 0), tapId);
        sim.tick(5);
        capture.packets.clear();
        assertEquals("ok", sim.ping(hosts.get(0), address(hosts.get(1))));
        sim.tick(5);
        assertEquals(List.of(), capture.packets);

        sim.engine.approve(at(0, 0, 0), tapId);
        sim.tick(5);
        assertEquals("ok", sim.ping(hosts.get(0), address(hosts.get(1))));
        sim.tick(1);
        assertNotNull(capture.packets.stream().findAny().orElse(null));

        capture.tap.close();
        capture.packets.clear();
        sim.ping(hosts.get(0), address(hosts.get(1)));
        sim.tick(5);
        assertEquals(List.of(), capture.packets);
    }

    @Test
    void manyComputersDoNotGuessADevicePasswordFaster() {
        var sim = new Sim();
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        sim.engine.setDevicePassword(at(0, 0, 0), "right".getBytes(StandardCharsets.UTF_8));
        var wrong = "wrong".getBytes(StandardCharsets.UTF_8);
        for (int computer = 1; computer <= 6; computer++) {
            for (int i = 0; i < 5; i++) sim.engine.unlockDevice(computer, at(0, 0, 0), wrong);
        }
        expectCode("rate_limited", () -> sim.engine.unlockDevice(7, at(0, 0, 0), wrong));
    }
}
