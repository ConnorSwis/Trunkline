package dev.trunkline.client.screen;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.mod.gui.screen.DeviceRow;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.gui.screen.RouterView;
import dev.trunkline.mod.gui.screen.SwitchView;
import java.util.List;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

/** Which updates of a view leave a router's or a switch's widgets in place. */
class CountersTest {
    private static final Health HEALTH = new Health(Health.Level.ONLINE, Health.Msg.of("health.router_one"), List.of());

    private static RouterView router(String name, long port, long device, long used, long moved) {
        var side = new RouterView.Port(0, "", true, true, true, "192.168.1.1/24", true, "", "", "", "", List.of(),
                null, 1, port, port, port, port, port);
        var computer = new DeviceRow("02:00:00:00:00:01", 0, "192.168.1.2", "", "", DeviceRow.Kind.COMPUTER, 1, "",
                false, true, true, device, device);
        var customer = new RouterView.Customer("02:00:00:00:00:01", "Till", "Till", "", "open", 0, 0, -1, -1, false,
                false, used, true);
        var deal = new RouterView.Deal("other", true, 0, -1, true, "active", moved);
        return new RouterView(BlockPos.ZERO, true, 1, HEALTH, name, "", List.of(side), List.of(computer), List.of(),
                List.of(), List.of(), false, "id", 0, true, RouterView.Access.HIDDEN, List.of(customer),
                new RouterView.Business("", "", "", false, List.of(deal)));
    }

    @Test
    void trafficAloneRebuildsNothing() {
        var before = router("R", 1, 1, 1, 1);
        for (var page : List.of("overview", "ports", "devices", "rules", "routes", "traffic")) {
            assertTrue(Counters.only(before, router("R", 9, 9, 9, 9), page), page);
        }
        assertTrue(Counters.only(before, router("R", 9, 9, 1, 1), "customers"));
        assertTrue(Counters.only(before, router("R", 9, 9, 1, 1), "settings"));
    }

    @Test
    void whatAPageWritesOutStillRebuildsIt() {
        var before = router("R", 1, 1, 1, 1);
        assertFalse(Counters.only(before, router("R", 1, 1, 9, 1), "customers"));
        assertFalse(Counters.only(before, router("R", 1, 1, 1, 9), "settings"));
        assertFalse(Counters.only(before, router("Renamed", 9, 9, 9, 9), "overview"));
    }

    @Test
    void theSameViewAgainIsRebuilt() {
        // The server sends it after an action which changed nothing: a clicked control must show the truth again.
        assertFalse(Counters.only(router("R", 1, 1, 1, 1), router("R", 1, 1, 1, 1), "overview"));
    }

    @Test
    void aSwitchToo() {
        var before = new SwitchView(BlockPos.ZERO, true, 1, HEALTH, "S", List.of(), List.of(), 1, 1, 0, "id", false);
        var busier = new SwitchView(BlockPos.ZERO, true, 1, HEALTH, "S", List.of(), List.of(), 9, 9, 2, "id", false);
        var renamed = new SwitchView(BlockPos.ZERO, true, 1, HEALTH, "T", List.of(), List.of(), 9, 9, 2, "id", false);
        assertTrue(Counters.only(before, busier, "overview"));
        assertFalse(Counters.only(before, renamed, "overview"));
    }
}
