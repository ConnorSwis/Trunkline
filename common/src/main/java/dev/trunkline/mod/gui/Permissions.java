package dev.trunkline.mod.gui;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.net.NetworkService;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

/**
 * Who may configure a device: the player who owns it, and operators. A device nobody owns is for operators. A
 * device with a password is for whoever has typed it, see {@link Access}.
 */
public final class Permissions {
    /** How far from a device its screen may be used. */
    public static final double REACH = 8;

    private Permissions() {
    }

    public static UUID owner(NetworkService service, NodePos pos) {
        var rack = service.racks().get(pos);
        if (rack != null) return rack.owner();
        var node = service.engine().node(pos);
        if (node == null || node.attribute("owner").isEmpty()) return null;
        try {
            return UUID.fromString(node.attribute("owner"));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static boolean canManage(NetworkService service, ServerPlayer player, NodePos pos) {
        return Access.may(service, player, pos) == Access.Level.MANAGE;
    }

    public static void requireManage(NetworkService service, ServerPlayer player, NodePos pos) {
        var level = Access.may(service, player, pos);
        if (level == Access.Level.LOCKED) {
            throw new NetException("denied", "the device has a password: open it and type it first");
        }
        if (level != Access.Level.MANAGE) {
            throw new NetException("denied", "only the owner of the device or an operator can do that");
        }
    }
}
