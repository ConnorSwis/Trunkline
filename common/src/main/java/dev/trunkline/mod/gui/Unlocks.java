package dev.trunkline.mod.gui;

import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.platform.Platform;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * Which players have typed which device's password. Kept until they leave; a new password makes a new stamp, so
 * every unlock of the old one is worthless. Wrong tries are counted for each player, over relogging too. Server
 * thread only.
 */
public final class Unlocks {
    /** Wrong tries a minute for one device, and for all devices together. */
    public static final int TRIES = 5;
    private static final int TRIES_EVERYWHERE = 30;
    private static final int MINUTE = 1200;

    private record Wrong(NodePos device, long at) {
    }

    /** What the locked screen a player has open leads to. */
    private record Pending(NodePos device, BlockPos pos, String dimension, Runnable open, String skipKey,
            Runnable skip, boolean home) {
    }

    private static final Map<UUID, Map<NodePos, Object>> HELD = new HashMap<>();
    /** Home passwords of managed routers, apart: they give less. */
    private static final Map<UUID, Map<NodePos, Object>> HOME = new HashMap<>();
    private static final Map<UUID, Deque<Wrong>> WRONG = new HashMap<>();
    private static final Map<UUID, Pending> PENDING = new HashMap<>();

    private Unlocks() {
    }

    static boolean holds(ServerPlayer player, NodePos device, Object stamp) {
        var mine = HELD.get(player.getUUID());
        return mine != null && mine.get(device) == stamp;
    }

    static boolean holdsHome(ServerPlayer player, NodePos device, Object stamp) {
        var mine = HOME.get(player.getUUID());
        return mine != null && mine.get(device) == stamp;
    }

    static void forget(ServerPlayer player, NodePos device) {
        var mine = HELD.get(player.getUUID());
        if (mine != null) mine.remove(device);
        var home = HOME.get(player.getUUID());
        if (home != null) home.remove(device);
    }

    /** As {@link #setBy}, for the home password. */
    public static void setHomeBy(NetworkService service, ServerPlayer player, NodePos pos) {
        var device = Access.device(service, pos);
        var stamp = Access.homeStamp(service, device);
        if (stamp != null) HOME.computeIfAbsent(player.getUUID(), id -> new HashMap<>()).put(device, stamp);
    }

    /** A player who leaves types their passwords again. */
    public static void playerLeft(ServerPlayer player) {
        HELD.remove(player.getUUID());
        HOME.remove(player.getUUID());
        PENDING.remove(player.getUUID());
    }

    /** Whoever sets a password has typed it just now, so their screen stays open. */
    public static void setBy(NetworkService service, ServerPlayer player, NodePos pos) {
        var device = Access.device(service, pos);
        var stamp = Access.stamp(service, device);
        if (stamp != null) HELD.computeIfAbsent(player.getUUID(), id -> new HashMap<>()).put(device, stamp);
    }

    private static int triesLeft(ServerPlayer player, NodePos device) {
        var wrong = WRONG.get(player.getUUID());
        if (wrong == null) return TRIES;
        long now = player.server.getTickCount();
        // A tick from the future is from an earlier server in the same game.
        wrong.removeIf(w -> now - w.at() >= MINUTE || w.at() > now);
        if (wrong.size() >= TRIES_EVERYWHERE) return 0;
        return (int) Math.max(0, TRIES - wrong.stream().filter(w -> w.device().equals(device)).count());
    }

    static void ask(NetworkService service, ServerPlayer player, NodePos device, BlockPos pos, Runnable open,
            String skipKey, Runnable skip, boolean home) {
        var pending = new Pending(device, pos.immutable(), player.level().dimension().location().toString(), open,
                skipKey, skip, home);
        PENDING.put(player.getUUID(), pending);
        send(player, pending, "");
    }

    private static void send(ServerPlayer player, Pending pending, String message) {
        if (Platform.get().canSend(player, LockedPackets.Locked.TYPE)) {
            var block = player.serverLevel().getBlockState(pending.pos()).getBlock().getDescriptionId();
            int tries = triesLeft(player, pending.device());
            Platform.get().send(player, new LockedPackets.Locked(pending.pos(), block, tries,
                    tries == 0 ? "rate_limited" : message, pending.skipKey()));
        } else {
            player.displayClientMessage(Component.translatable("gui.trunkline.locked.no_screen"), true);
        }
    }

    /** What the client typed, or its wish for the button beside it. Nothing in it is trusted. */
    static void answer(NetworkService service, ServerPlayer player, BlockPos pos, String password, boolean skip) {
        var pending = PENDING.get(player.getUUID());
        if (pending == null || !pending.pos().equals(pos) || player.isSpectator() || !player.isAlive()
                || !pending.dimension().equals(player.level().dimension().location().toString())
                || !player.serverLevel().isLoaded(pos)
                || player.position().distanceToSqr(pos.getCenter()) > Permissions.REACH * Permissions.REACH) {
            return;
        }
        if (skip) {
            if (pending.skip() == null) return;
            PENDING.remove(player.getUUID());
            pending.skip().run();
            return;
        }
        var stamp = Access.stamp(service, pending.device());
        var home = pending.home() ? Access.homeStamp(service, pending.device()) : null;
        if (stamp != null || home != null) {
            if (triesLeft(player, pending.device()) == 0) {
                send(player, pending, "rate_limited");
                return;
            }
            var bytes = password.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > 0 && stamp != null && Access.check(service, pending.device(), bytes)) {
                HELD.computeIfAbsent(player.getUUID(), id -> new HashMap<>()).put(pending.device(), stamp);
            } else if (bytes.length > 0 && home != null
                    && service.engine().checkHomePassword(pending.device(), bytes)) {
                HOME.computeIfAbsent(player.getUUID(), id -> new HashMap<>()).put(pending.device(), home);
            } else {
                WRONG.computeIfAbsent(player.getUUID(), id -> new ArrayDeque<>())
                        .add(new Wrong(pending.device(), player.server.getTickCount()));
                send(player, pending, "wrong");
                return;
            }
        }
        PENDING.remove(player.getUUID());
        pending.open().run();
    }
}
