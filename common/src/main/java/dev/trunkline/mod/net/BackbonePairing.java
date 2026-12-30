package dev.trunkline.mod.net;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.gui.Permissions;
import java.util.Collections;
import java.util.Map;
import net.minecraft.server.level.ServerPlayer;

/** Links two backbone terminals. Both must be the player's own (or the player an operator). Server thread only. */
public final class BackbonePairing {
    private BackbonePairing() {
    }

    public static void pair(NetworkService service, ServerPlayer player, NodePos first, NodePos second) {
        check(service, first, second);
        for (var pos : new NodePos[] { first, second }) Permissions.requireManage(service, player, pos);
        link(service, first, second);
    }

    /** Whether the two may be linked at all, whoever asks. */
    public static void check(NetworkService service, NodePos first, NodePos second) {
        if (!service.engine().limits().backboneEnabled) {
            throw new NetException("denied", "backbone links are turned off on this server");
        }
        if (first.equals(second)) throw new NetException("invalid", "a terminal cannot be paired with itself");
        var engine = service.engine();
        if (!engine.locked(() -> engine.backboneBudget().allows(first, second))) {
            throw new NetException("denied", "links within one dimension are off here; run a cable instead");
        }
        for (var pos : new NodePos[] { first, second }) {
            var node = service.engine().node(pos);
            if (node == null || node.kind() != NodeKind.BACKBONE) {
                throw new NetException("not_found", "there is no backbone terminal at " + pos);
            }
        }
    }

    /** Links them, ending what each was linked to. The caller has checked who is asking, and {@link #check}. */
    public static void link(NetworkService service, NodePos first, NodePos second) {
        unlink(service, first);
        unlink(service, second);
        service.changeSettings(first, Map.of(DeviceSettings.PAIR, second.toString()));
        service.changeSettings(second, Map.of(DeviceSettings.PAIR, first.toString()));
    }

    /** Ends the link of a terminal at both ends. The caller has checked who is asking. */
    public static void unlink(NetworkService service, NodePos pos) {
        var node = service.engine().node(pos);
        if (node == null) return;
        var other = node.attribute(DeviceSettings.PAIR);
        if (other.isEmpty()) return;
        var remove = Collections.<String, String>singletonMap(DeviceSettings.PAIR, null);
        service.changeSettings(pos, remove);
        var partner = service.engine().node(NodePos.parse(other));
        if (partner != null && partner.attribute(DeviceSettings.PAIR).equals(pos.toString())) {
            service.changeSettings(partner.pos(), remove);
        }
    }
}
