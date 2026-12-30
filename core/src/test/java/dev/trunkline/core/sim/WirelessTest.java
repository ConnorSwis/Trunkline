package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.address;
import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.WirelessNetwork;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WirelessTest {
    private final Sim sim = new Sim();

    /** A router and switch with an open AP, a locked AP and a locked tower (same ssid), 40 blocks apart. */
    private HostStack world() {
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        sim.cable(Medium.FIBER, 1, 130, 0, 0);
        sim.device(NodeKind.ACCESS_POINT, 10, 1, 0, Map.of("ssid", "guest"));
        sim.device(NodeKind.ACCESS_POINT, 50, 1, 0, Map.of("ssid", "home", "key", "s3cret", "range", "30"));
        sim.device(NodeKind.TOWER, 90, 1, 0, Map.of("channel", "home", "key", "s3cret", "range", "30"));
        sim.engine.attachWireless(5, "wlan0", sim.engine.newDeviceId(), at(30, 1, 0));
        var host = sim.engine.host(5);
        sim.addressed(host);
        return host;
    }

    private static List<String> names(List<WirelessNetwork> networks) {
        return networks.stream().map(n -> n.ssid() + "/" + n.kind() + (n.locked() ? "/locked" : "")
                + (n.joined() ? "/joined" : "")).toList();
    }

    private String associated(HostStack host) {
        return names(host.networks("wlan0").stream().filter(WirelessNetwork::joined).toList()).toString();
    }

    @Test
    void networksAreListedByDistanceAndTheNearestOpenOneIsUsed() {
        var host = world();
        assertEquals(List.of("guest/ap/joined", "home/ap/locked"), names(host.networks("wlan0")));
        assertEquals(20.0, host.networks("wlan0").getFirst().distance(), 0.5);
    }

    @Test
    void networksCarryTheirCarrierAndASignalStrength() {
        sim.device(NodeKind.ROUTER, 0, 0, 0);
        sim.cable(Medium.FIBER, 1, 130, 0, 0);
        sim.device(NodeKind.ACCESS_POINT, 10, 1, 0, Map.of("ssid", "cell", "range", "40", "carrier", "tel.craft"));
        sim.engine.attachWireless(5, "wlan0", sim.engine.newDeviceId(), at(10, 1, 0));
        var host = sim.engine.host(5);
        sim.addressed(host);
        var expected = Map.of(0, 4, 10, 4, 11, 3, 20, 3, 21, 2, 30, 2, 31, 1, 40, 1);
        expected.forEach((distance, bars) -> {
            sim.engine.moveWireless(5, "wlan0", at(10 + distance, 1, 0));
            var network = host.networks("wlan0").getFirst();
            assertEquals(bars, network.signal(), "at " + distance + " blocks");
            assertEquals("tel.craft", network.carrier());
        });
        sim.engine.moveWireless(5, "wlan0", at(51, 1, 0));
        assertTrue(host.networks("wlan0").isEmpty());
        assertEquals(0, WirelessNetwork.signal(41, 40));
    }

    @Test
    void joiningNeedsTheKeyAndWrongKeysAreRateLimited() {
        var host = world();
        Sim.expectCode("denied", () -> host.join("wlan0", "home", ""));
        for (int i = 0; i < 5; i++) Sim.expectCode("denied", () -> host.join("wlan0", "home", "guess"));
        Sim.expectCode("rate_limited", () -> host.join("wlan0", "home", "s3cret"));
        Sim.expectCode("not_found", () -> host.join("wlan0", "nowhere", ""));
        Sim.expectCode("invalid", () -> host.join("wlan0", "", ""));
        sim.tick(1201);
        host.join("wlan0", "home", "s3cret");
        assertEquals("[home/ap/locked/joined]", associated(host));
        host.leave("wlan0");
        assertEquals("[guest/ap/joined]", associated(host));
    }

    @Test
    void aJoinedNetworkIsRoamedBetweenAccessPointsAndTowers() {
        var host = world();
        host.join("wlan0", "home", "s3cret");
        sim.tick(10);
        var first = address(host);
        sim.engine.moveWireless(5, "wlan0", at(70, 1, 0));
        sim.tick(10);
        assertEquals("[home/ap/locked/joined]", associated(host));
        sim.engine.moveWireless(5, "wlan0", at(80, 1, 0));
        sim.tick(10);
        assertEquals("[home/tower/locked/joined]", associated(host));
        assertEquals(first, address(host), "same segment, same address");
        assertEquals("ok", sim.ping(host, host.interfaces().getFirst().gateway()));
        sim.engine.moveWireless(5, "wlan0", at(130, 1, 0));
        sim.tick(5);
        assertEquals("no_link", host.interfaces().getFirst().reason(), "the open network is not used instead");
    }

    @Test
    void theChosenNetworkIsSaved() {
        var host = world();
        host.join("wlan0", "home", "s3cret");
        var device = host.interfaces().getFirst().deviceId();
        var next = new Sim();
        next.engine = NetEngine.load(new NetLimits(), 3, next::record, PersistenceTest.copy(sim.engine.save()));
        next.engine.attachWireless(9, "wlan0", device, at(30, 1, 0));
        next.tick(3);
        var restored = next.engine.host(9);
        assertEquals(List.of("guest/ap", "home/ap/locked/joined"), names(restored.networks("wlan0")));
    }

    @Test
    void onlyWirelessInterfacesJoinNetworks() {
        world();
        var wired = sim.computer(6, 3, 0, 1);
        Sim.expectCode("invalid", () -> wired.networks("eth0"));
        Sim.expectCode("invalid", () -> wired.join("eth0", "home", "s3cret"));
        Sim.expectCode("not_found", () -> wired.leave("wlan0"));
    }

    @Test
    void passThroughDevicesCountTheFramesTheyCarry() {
        var host = world();
        sim.device(NodeKind.SWITCH, 3, 1, 0);
        var wired = sim.computer(6, 3, 2, 0);
        sim.addressed(wired);
        var before = sim.engine.deviceCounters(at(10, 1, 0));
        var switchBefore = sim.engine.deviceCounters(at(3, 1, 0));
        var towerBefore = sim.engine.deviceCounters(at(90, 1, 0));
        assertEquals("ok", sim.ping(wired, address(host)));
        var after = sim.engine.deviceCounters(at(10, 1, 0));
        assertEquals(before.rxPackets() + 2, after.rxPackets(), "request and reply cross the access point");
        assertEquals(before.txPackets() + 2, after.txPackets());
        assertTrue(after.rxBytes() > before.rxBytes());
        assertEquals(switchBefore.rxPackets() + 2, sim.engine.deviceCounters(at(3, 1, 0)).rxPackets());
        assertEquals(towerBefore, sim.engine.deviceCounters(at(90, 1, 0)), "off the path");
        sim.engine.faults().loss(1);
        sim.engine.host(6).datagramSend(sim.engine.host(6).datagramOpen(0).id(), address(host), 9, new byte[10]);
        assertEquals(1, sim.engine.deviceCounters(at(3, 1, 0)).drops());
        sim.engine.faults().clear();
        assertTrue(sim.engine.deviceCounters(at(0, 0, 0)).txPackets() > 0);
        assertTrue(sim.engine.deviceCounters(at(3, 2, 0)).txPackets() > 0);
        Sim.expectCode("not_found", () -> sim.engine.deviceCounters(at(99, 9, 9)));
    }

    @Test
    void backboneTerminalsCountToo() {
        sim.device(NodeKind.BACKBONE, 0, 0, 0, Map.of("pair", at(5000, 0, 0).toString()));
        sim.device(NodeKind.BACKBONE, 5000, 0, 0, Map.of("pair", at(0, 0, 0).toString()));
        var a = sim.computer(1, 1, 0, 0);
        var b = sim.computer(2, 5001, 0, 0);
        a.configureStatic("eth0", dev.trunkline.core.addr.Cidr.parse("10.9.0.1/24"), null, List.of());
        b.configureStatic("eth0", dev.trunkline.core.addr.Cidr.parse("10.9.0.2/24"), null, List.of());
        sim.tick(3);
        assertEquals("ok", sim.ping(a, Ip4.parse("10.9.0.2")));
        assertEquals(2, sim.engine.deviceCounters(at(0, 0, 0)).rxPackets());
        assertEquals(2, sim.engine.deviceCounters(at(5000, 0, 0)).rxPackets());
    }

    @Test
    void provisioningFollowsTheComputerOrTheInterface() {
        var host = world();
        var device = host.interfaces().getFirst().deviceId();
        assertNull(host.provision());
        sim.engine.setProvision(device, "kiosk", Map.of("page", "a"));
        assertEquals("kiosk", host.provision().get("role"));
        sim.engine.setProvision(5, "server", Map.of());
        assertEquals("server", host.provision().get("role"), "the computer's own comes first");
        sim.engine.setProvision(5, null, null);
        var next = new Sim();
        next.engine = NetEngine.load(new NetLimits(), 3, next::record, PersistenceTest.copy(sim.engine.save()));
        next.engine.attachWireless(9, "wlan0", device, at(30, 1, 0));
        assertEquals(Map.of("page", "a"), next.engine.host(9).provision().get("config"));
        next.engine.setProvision(device, null, null);
        assertNull(next.engine.host(9).provision());
    }
}
