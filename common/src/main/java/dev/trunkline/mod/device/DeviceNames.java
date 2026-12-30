package dev.trunkline.mod.device;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.lamp.SignalLampBlockEntity;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.util.Collections;
import java.util.HashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * The one optional name every device block has. A router keeps it with its other settings, any other node of the
 * network as an attribute, and a rack or signal lamp, which are not nodes, in its block entity. A device with a
 * password gives its name to nobody who has not unlocked it. Server thread only.
 */
public final class DeviceNames {
    private DeviceNames() {
    }

    /** The name of the node at {@code pos}, whoever asks; "" if it has none. */
    public static String of(NetworkService service, NodePos pos) {
        var engine = service.engine();
        var node = engine.node(pos);
        if (node == null) return "";
        return node.kind() == NodeKind.ROUTER ? engine.router(pos).name() : node.attribute(DeviceSettings.NAME);
    }

    /** The name of the device block {@code entity}; "" for none, and for something which is not a device. */
    public static String of(BlockEntity entity) {
        if (entity instanceof SignalLampBlockEntity lamp) return lamp.name();
        if (!(entity instanceof DeviceBlockEntity device) || entity.getLevel() == null) return "";
        var service = NetworkService.current();
        var node = Positions.node(entity.getLevel(), entity.getBlockPos());
        if (service != null && service.engine() != null && service.engine().node(node) != null) {
            return of(service, node);
        }
        return device.settings().getOrDefault(DeviceSettings.NAME, "");
    }

    /**
     * Gives the device a name, or takes it away with "". The caller has checked who is asking. Fails with
     * {@code invalid} for a name which is too long or cannot be shown.
     */
    public static void set(BlockEntity entity, String name) {
        var clean = RouterState.checkName(name);
        if (entity instanceof SignalLampBlockEntity lamp) {
            lamp.setName(clean);
            return;
        }
        if (!(entity instanceof DeviceBlockEntity device) || entity.getLevel() == null) return;
        var service = NetworkService.current();
        var pos = Positions.node(entity.getLevel(), entity.getBlockPos());
        var node = service == null || service.engine() == null ? null : service.engine().node(pos);
        if (node == null) {
            var next = new HashMap<>(device.settings());
            if (clean.isEmpty()) next.remove(DeviceSettings.NAME);
            else next.put(DeviceSettings.NAME, clean);
            device.setSettings(next);
        } else if (node.kind() == NodeKind.ROUTER) {
            service.engine().router(pos).setName(clean);
        } else {
            service.changeSettings(pos,
                    Collections.singletonMap(DeviceSettings.NAME, clean.isEmpty() ? null : clean));
        }
    }

    /** The name for a list on a screen of {@code player}: "" if the device is locked for them. */
    public static String seen(NetworkService service, ServerPlayer player, NodePos pos) {
        return pos == null || Access.locked(service, player, pos) ? "" : of(service, pos);
    }

    /** The name for a list a computer reads: "" if the device has a password the computer has not given. */
    public static String heard(NetworkService service, int computer, NodePos pos) {
        return pos == null || Access.hasPassword(service, pos) && !service.engine().isUnlocked(computer, pos)
                ? "" : of(service, pos);
    }

    /** A name from an anvil, made to fit the rules. */
    public static String clean(String name) {
        var out = name.replaceAll("[\\p{Cntrl}\u00A7]", "").strip();
        return out.length() > RouterState.MAX_NAME ? out.substring(0, RouterState.MAX_NAME).strip() : out;
    }

    /**
     * A device was placed from {@code stack}: an item named on an anvil names the device. A device which came back
     * with a password, or which is another player's, keeps its own name.
     */
    public static void fromItem(Level level, BlockPos pos, ItemStack stack, LivingEntity placer) {
        var custom = stack.get(DataComponents.CUSTOM_NAME);
        if (custom == null || !(level instanceof ServerLevel) || !(placer instanceof ServerPlayer player)) return;
        var name = clean(custom.getString());
        var entity = level.getBlockEntity(pos);
        if (name.isEmpty() || !(entity instanceof DeviceHolder holder)) return;
        var service = NetworkService.current();
        var node = Positions.node(level, pos);
        if (service != null && service.engine() != null && Access.hasPassword(service, node)) {
            if (Access.locked(service, player, node)) return;
        } else if (!player.hasPermissions(2) && !player.getUUID().equals(holder.owner())) {
            return;
        }
        set(entity, name);
    }
}
