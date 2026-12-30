package dev.trunkline.mod.gui;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.locker.LockerData;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * What a player may do with a device. A device with a password shows nothing to anybody, its owner and operators
 * included, until they have typed it; typing it gives full management until they leave. Without a password the
 * owner and operators manage and everybody else looks. A managed router also has a home password, which gives its
 * home side and nothing else; to everybody without either password it shows only the prompt. Server thread only.
 */
public final class Access {
    public enum Level {
        MANAGE, HOME, VIEW, LOCKED
    }

    private Access() {
    }

    /** The device a position belongs to: a mast is part of the tower under it. */
    static NodePos device(NetworkService service, NodePos pos) {
        var engine = service.engine();
        var at = pos;
        var node = engine == null ? null : engine.node(at);
        while (node != null && node.kind() == NodeKind.TOWER_MAST) {
            at = new NodePos(at.dim(), at.x(), at.y() - 1, at.z());
            node = engine.node(at);
        }
        return node == null ? pos : at;
    }

    /** Stands for the password the device has now, or null if it has none. A locker keeps its own. */
    /** The locker record here, unless another kind of device stands where a locker vanished unnoticed. */
    private static LockerData.Entry locker(NetworkService service, NodePos pos) {
        var engine = service.engine();
        var node = engine == null ? null : engine.node(pos);
        return node != null && node.kind() != NodeKind.LOCKER ? null : LockerData.get(service.server()).find(pos);
    }

    static Object stamp(NetworkService service, NodePos pos) {
        var locker = locker(service, pos);
        if (locker != null && locker.passwordStamp() != null) return locker.passwordStamp();
        var engine = service.engine();
        return engine == null ? null : engine.devicePasswordStamp(pos);
    }

    static boolean check(NetworkService service, NodePos pos, byte[] password) {
        var locker = locker(service, pos);
        if (locker != null && locker.passwordStamp() != null) return locker.checkPassword(password);
        var engine = service.engine();
        return engine != null && engine.checkDevicePassword(pos, password);
    }

    /** Stands for the home password, which only a managed router has; or null. */
    static Object homeStamp(NetworkService service, NodePos pos) {
        var engine = service.engine();
        return engine == null || !engine.managed(pos) ? null : engine.homePasswordStamp(pos);
    }

    public static boolean hasPassword(NetworkService service, NodePos pos) {
        var device = device(service, pos);
        return stamp(service, device) != null || service.engine() != null && service.engine().managed(device);
    }

    public static Level may(NetworkService service, ServerPlayer player, NodePos pos) {
        var device = device(service, pos);
        var stamp = stamp(service, device);
        if (stamp != null && Unlocks.holds(player, device, stamp)) return Level.MANAGE;
        if (stamp == null && (player.hasPermissions(2)
                || player.getUUID().equals(Permissions.owner(service, device)))) {
            return Level.MANAGE;
        }
        var home = homeStamp(service, device);
        if (home != null && Unlocks.holdsHome(player, device, home)) return Level.HOME;
        return stamp != null || service.engine() != null && service.engine().managed(device) ? Level.LOCKED
                : Level.VIEW;
    }

    /**
     * Whether the player is shut out of the device. The home password counts as shut out too: what it gives is asked
     * for by name, with {@link #may} or {@link #gateHome}.
     */
    public static boolean locked(NetworkService service, ServerPlayer player, NodePos pos) {
        var level = may(service, player, pos);
        return level == Level.LOCKED || level == Level.HOME;
    }

    /**
     * Call first wherever a screen opens. False and nothing done if the device is not locked for this player;
     * otherwise the locked screen has been sent, and {@code open} runs after the right password.
     */
    public static boolean gate(NetworkService service, ServerPlayer player, BlockPos pos, Runnable open) {
        return gate(service, player, pos, open, "", null);
    }

    /** As {@link #gate}, with a button for what stays possible without the password. */
    public static boolean gate(NetworkService service, ServerPlayer player, BlockPos pos, Runnable open,
            String skipKey, Runnable skip) {
        var node = Positions.node(player.level(), pos);
        if (!locked(service, player, node)) return false;
        var device = device(service, node);
        if (stamp(service, device) == null && skip == null) {
            // A managed router without a device password: nothing to type here gives this.
            player.displayClientMessage(Component.translatable("gui.trunkline.device.denied"), true);
            return true;
        }
        Unlocks.ask(service, player, device, pos, open, skipKey, skip, false);
        return true;
    }

    /** The gate of the router screen, which the home password opens too. */
    public static boolean gateHome(NetworkService service, ServerPlayer player, BlockPos pos, Runnable open) {
        var node = Positions.node(player.level(), pos);
        if (may(service, player, node) != Level.LOCKED) return false;
        Unlocks.ask(service, player, device(service, node), pos, open, "", null, true);
        return true;
    }

    /** "Lock now": the player types the password again the next time. */
    public static void lockNow(NetworkService service, ServerPlayer player, NodePos pos) {
        Unlocks.forget(player, device(service, pos));
    }
}
