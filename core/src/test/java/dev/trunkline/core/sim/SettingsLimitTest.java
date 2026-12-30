package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.host.HostStack;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A program which changes its network settings in a loop must not rebuild the whole network for ever. */
class SettingsLimitTest {
    /** How many of {@code calls} were taken; the rest must be refused as too many. */
    private static int taken(int calls, java.util.function.IntConsumer call) {
        int taken = 0;
        for (int i = 0; i < calls; i++) {
            try {
                call.accept(i);
                taken++;
            } catch (NetException e) {
                assertEquals("rate_limited", e.code);
            }
        }
        return taken;
    }

    @Test
    void addressChangesInALoopRebuildOnlySoOften() {
        var sim = new Sim();
        var host = sim.lan(1).getFirst();
        sim.tick(5);
        long before = sim.engine.work().refreshes();
        int burst = sim.engine.limits().settingsBurst;
        assertEquals(burst, taken(2000, i -> {
            // Never what is set already, so every call is a change.
            host.configureStatic("eth0", Cidr.parse("10.9." + i / 200 + "." + (2 + i % 200) + "/24"), null, List.of());
            host.interfaces();
        }));
        long refreshes = sim.engine.work().refreshes() - before;
        assertTrue(refreshes <= burst + 1, "refreshes " + refreshes);
        // Asking for what is set already is not a change.
        var last = host.interfaces().getFirst().address();
        for (int i = 0; i < 50; i++) host.configureStatic("eth0", last, null, List.of());
        // Time gives more.
        sim.tick(sim.engine.limits().settingsRefillTicks);
        assertEquals(1, taken(5, i -> host.configureStatic("eth0", Cidr.parse("192.168.0." + (10 + i) + "/24"), null,
                List.of())));
    }

    @Test
    void oneComputersLimitIsItsOwnAndARefusedCallChangesNothing() {
        var limits = new NetLimits();
        limits.settingsBurst = 1;
        var sim = new Sim(limits);
        var hosts = sim.lan(2);
        sim.tick(20);
        HostStack first = hosts.get(0), second = hosts.get(1);
        first.configureStatic("eth0", Cidr.parse("192.168.0.2/24"), null, List.of());
        Sim.expectCode("rate_limited", () -> first.configureDhcp("eth0"));
        assertEquals("192.168.0.2/24", first.interfaces().getFirst().address().toString());
        second.configureStatic("eth0", Cidr.parse("192.168.0.3/24"), null, List.of());
    }

    @Test
    void joiningAndLeavingInALoopIsLimitedToo() {
        var limits = new NetLimits();
        limits.settingsBurst = 6;
        var sim = new Sim(limits);
        sim.device(NodeKind.ACCESS_POINT, 0, 0, 0, Map.of("ssid", "guest"));
        sim.engine.attachWireless(5, "wlan0", sim.engine.newDeviceId(), at(1, 0, 0));
        var host = sim.engine.host(5);
        long before = sim.engine.work().refreshes();
        // After the sixth change the calls which would change something are refused.
        assertEquals(50 + 3, taken(100, i -> {
            if (i % 2 == 0) host.join("wlan0", "guest", "");
            else host.leave("wlan0");
            host.interfaces();
        }));
        assertTrue(sim.engine.work().refreshes() - before <= 7);
    }

    @Test
    void changingSettingsAloneDoesNotRebuildForEveryCall() {
        var sim = new Sim();
        var host = sim.lan(1).getFirst();
        sim.tick(5);
        long before = sim.engine.work().refreshes();
        for (int i = 0; i < 20; i++) {
            host.configureStatic("eth0", Cidr.parse("192.168.0." + (2 + i) + "/24"), null, List.of());
        }
        assertEquals(before, sim.engine.work().refreshes());
        assertEquals("192.168.0.21/24", host.interfaces().getFirst().address().toString());
        assertEquals(before + 1, sim.engine.work().refreshes());
    }
}
