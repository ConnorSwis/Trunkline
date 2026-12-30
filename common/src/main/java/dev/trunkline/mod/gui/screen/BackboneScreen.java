package dev.trunkline.mod.gui.screen;

import static dev.trunkline.mod.gui.screen.Screens.Result.done;
import static dev.trunkline.mod.gui.screen.Screens.Result.refused;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.net.BackbonePairing;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.component.CustomData;

/** The state and the actions of the backbone terminal screen. */
final class BackboneScreen {
    /** The key the analyzer keeps the first terminal of a pair under (see AnalyzerItem). */
    private static final String ANALYZER_FIRST = "trunklinePairWith";

    private BackboneScreen() {
    }

    static BackboneView view(NetworkService service, ServerPlayer player, BlockPos block, NodePos pos,
            boolean manage) {
        var engine = service.engine();
        var node = engine.node(pos);
        boolean enabled = engine.limits().backboneEnabled;
        var pair = node == null ? "" : node.attribute(DeviceSettings.PAIR);
        var partner = pair.isEmpty() ? null : NodePos.parse(pair);
        var other = partner == null ? null : engine.node(partner);
        boolean present = other != null && other.kind() == NodeKind.BACKBONE
                && other.attribute(DeviceSettings.PAIR).equals(pos.toString());
        boolean analyzer = false;
        var selected = BackboneView.Selected.NONE;
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            if (!stack.is(ModContent.NETWORK_ANALYZER)) continue;
            analyzer = true;
            var first = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag()
                    .getString(ANALYZER_FIRST);
            if (!first.isEmpty()) {
                selected = first.equals(pos.toString()) ? BackboneView.Selected.THIS : BackboneView.Selected.OTHER;
                break;
            }
        }
        var others = new ArrayList<BackboneView.Other>();
        if (manage && enabled) {
            for (var spec : engine.nodesOfKind(NodeKind.BACKBONE)) {
                if (spec.pos().equals(pos) || !Permissions.canManage(service, player, spec.pos())) continue;
                if (others.size() >= 100) break;
                boolean sameWorld = spec.pos().dim().equals(pos.dim());
                var link = spec.attribute(DeviceSettings.PAIR);
                others.add(new BackboneView.Other(spec.pos().toString(), Positions.block(spec.pos()),
                        dimension(spec.pos()), !link.isEmpty(),
                        Positions.block(link.isEmpty() ? spec.pos() : NodePos.parse(link)),
                        sameWorld ? (int) Math.round(spec.pos().distance(pos)) : -1));
            }
        }
        Health health;
        if (!enabled) {
            health = new Health(Health.Level.OFF, Health.Msg.of("health.backbone_off"), List.of());
        } else if (partner == null) {
            health = new Health(Health.Level.ATTENTION, Health.Msg.of("health.backbone_unpaired"), List.of());
        } else if (!present) {
            health = new Health(Health.Level.ATTENTION, Health.Msg.of("health.backbone_lost"), List.of());
        } else if (!engine.locked(() -> engine.backboneBudget().allows(pos, partner))) {
            health = new Health(Health.Level.ATTENTION, Health.Msg.of("health.backbone_same_world"), List.of());
        } else {
            health = new Health(Health.Level.ONLINE, Health.Msg.of("health.backbone_linked"), List.of());
        }
        boolean password = manage && node != null && engine.hasDevicePassword(pos);
        boolean shown = manage && partner != null;
        return new BackboneView(block, manage, Objects.hash(pair, password, present) & 0x7FFFFFFF, health, "",
                enabled, partner != null, shown ? Positions.block(partner) : block, shown ? dimension(partner) : "",
                present, analyzer, selected, others, password,
                manage && engine.deviceId(pos) != null ? engine.deviceId(pos).toString() : "");
    }

    private static String dimension(NodePos pos) {
        return pos.dim().substring(pos.dim().indexOf(':') + 1);
    }

    static Screens.Result act(NetworkService service, ServerPlayer player, NodePos pos, ScreenAction action) {
        if (action instanceof ScreenAction.SetPassword set) {
            service.engine().setDevicePassword(pos, set.password().isEmpty() ? null
                    : set.password().getBytes(StandardCharsets.UTF_8));
            return done(set.password().isEmpty() ? "password_removed" : "password_set");
        }
        if (!(action instanceof ScreenAction.Wireless wireless)) return refused("invalid");
        if (wireless.action() instanceof WirelessAction.Pair pair) {
            BackbonePairing.pair(service, player, pos, NodePos.parse(pair.other()));
            return done("paired");
        }
        if (wireless.action() instanceof WirelessAction.Unpair) {
            var node = service.engine().node(pos);
            if (node == null || node.attribute(DeviceSettings.PAIR).isEmpty()) return refused("not_paired");
            BackbonePairing.unlink(service, pos);
            return done("unpaired");
        }
        return refused("invalid");
    }
}
