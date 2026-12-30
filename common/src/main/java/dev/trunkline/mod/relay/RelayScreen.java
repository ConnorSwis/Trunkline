package dev.trunkline.mod.relay;

import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.relay.Relays;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.gui.screen.RelayView;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.Screens;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** The state and the actions of the relay's screen. The caller has checked who is asking. */
public final class RelayScreen {
    private RelayScreen() {
    }

    /** {@code showKey}: this screen has asked for the key. */
    public static RelayView view(NetworkService service, BlockPos block, NodePos pos, NetworkRelayBlockEntity relay,
            boolean manage, boolean showKey) {
        var engine = service.engine();
        var name = relay.name();
        var address = relay.address();
        var sides = new ArrayList<RelayView.Side>();
        for (var side : Direction.values()) {
            sides.add(new RelayView.Side(side.get3DDataValue(), manage ? relay.input(side) : 0,
                    manage ? relay.output(side) : 0));
        }
        Health health;
        if (address.isEmpty()) {
            var message = Health.Msg.of("problem.relay_no_address");
            health = new Health(Health.Level.ATTENTION, message,
                    List.of(new Health.Problem(message, Health.Fix.SHOW_HELP, -1)));
        } else {
            health = new Health(Health.Level.ONLINE, Health.Msg.of(relay.key().isEmpty() ? "health.relay_local"
                    : "health.relay_online"), List.of());
        }
        boolean passwordSet = manage && engine.hasDevicePassword(pos);
        boolean keySet = manage && !relay.key().isEmpty();
        var id = engine.deviceId(pos);
        return new RelayView(block, manage,
                Objects.hash(name, keySet, relay.attached(), passwordSet) & 0x7FFFFFFF, health, name,
                manage ? address : "", Relays.PORT, keySet, manage && showKey ? relay.key() : "",
                manage && relay.attached(), List.copyOf(sides), passwordSet,
                manage && id != null ? id.toString() : "");
    }

    public static Screens.Result act(NetworkService service, NodePos pos, NetworkRelayBlockEntity relay,
            ScreenAction action) {
        if (action instanceof ScreenAction.RelayNewKey) {
            relay.newKey();
            return Screens.Result.done("saved");
        }
        if (action instanceof ScreenAction.RelayAttached set) {
            relay.setAttached(set.on());
            return Screens.Result.done("saved");
        }
        if (action instanceof ScreenAction.RelayOutput set) {
            if (set.side() < 0 || set.side() > 5) return Screens.Result.refused("invalid");
            relay.output(Direction.from3DDataValue(set.side()), set.power());
            return Screens.Result.done("saved");
        }
        // Showing and hiding the key is the screen session's own; there is nothing to change here.
        if (action instanceof ScreenAction.RelayShowKey || action instanceof ScreenAction.RelayHideKey) {
            return new Screens.Result(true, "", "");
        }
        return Screens.shared(service, pos, action);
    }
}
