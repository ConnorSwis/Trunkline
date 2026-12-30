package dev.trunkline.mod.tap;

import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.Screens;
import dev.trunkline.mod.gui.screen.TapView;
import dev.trunkline.mod.net.NetworkService;
import java.util.List;
import java.util.Objects;
import net.minecraft.core.BlockPos;

/** The state and the actions of the cable tap's screen. The caller has checked who is asking. */
public final class TapScreen {
    private TapScreen() {
    }

    public static TapView view(NetworkService service, BlockPos block, NodePos pos, CableTapBlockEntity tap,
            boolean manage) {
        var engine = service.engine();
        var node = engine.node(pos);
        var name = node == null ? "" : node.attribute(DeviceSettings.NAME);
        var stats = tap.stats();
        var filter = tap.filter();
        boolean enabled = CableTapBlockEntity.enabled();
        boolean linked = node != null && engine.diagnoseDevice(pos).stream()
                .anyMatch(c -> c.name().equals("link") && c.ok());
        var health = !enabled ? attention("tap_off") : !linked ? attention("tap_no_cable")
                : new Health(Health.Level.ONLINE, Health.Msg.of(stats.running() ? "health.tap_running"
                        : "health.tap_stopped"), List.of());
        boolean passwordSet = manage && engine.hasDevicePassword(pos);
        var id = engine.deviceId(pos);
        return new TapView(block, manage, Objects.hash(name, stats.running(), filter, passwordSet) & 0x7FFFFFFF,
                health, name, enabled, manage && stats.running(), manage ? filter.proto() : "",
                manage ? filter.host() : "", manage ? filter.port() : 0, manage ? stats.seen() : 0,
                manage ? stats.copied() : 0, manage ? stats.dropped() : 0, manage ? stats.queued() : 0, passwordSet,
                manage && id != null ? id.toString() : "", "");
    }

    private static Health attention(String key) {
        var message = Health.Msg.of("problem." + key);
        return new Health(Health.Level.ATTENTION, message,
                List.of(new Health.Problem(message, Health.Fix.SHOW_HELP, -1)));
    }

    public static Screens.Result act(NetworkService service, NodePos pos, CableTapBlockEntity tap,
            ScreenAction action) {
        if (action instanceof ScreenAction.TapStart start) {
            tap.start(new CableTapBlockEntity.Filter(start.proto(), start.host(), start.port()));
            return Screens.Result.done("saved");
        }
        if (action instanceof ScreenAction.TapStop) {
            tap.stop();
            return Screens.Result.done("saved");
        }
        return Screens.shared(service, pos, action);
    }
}
