package dev.trunkline.mod.gui.screen;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.gui.ControlPackets;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.gui.Unlocks;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.mod.relay.NetworkRelayBlockEntity;
import dev.trunkline.mod.relay.RelayScreen;
import dev.trunkline.mod.tap.CableTapBlockEntity;
import dev.trunkline.mod.tap.TapScreen;
import dev.trunkline.platform.Platform;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;

/**
 * The screens built on typed state and actions (router, switch), decided entirely on the server. Every action is
 * checked again: same screen, within reach, block still there, still allowed, not too often, and based on the
 * configuration as it is now. Server thread only.
 */
public final class Screens {
    private static final int ACTIONS_PER_SECOND = 20;
    private static final int UPDATE_TICKS = 10;

    /** The outcome of an action: a translation key, and the server's own words for what was wrong. */
    public record Result(boolean ok, String key, String detail) {
        public static Result done(String key) {
            return new Result(true, "gui.trunkline.toast." + key, "");
        }

        public static Result refused(String key) {
            return new Result(false, "gui.trunkline.error." + key, "");
        }
    }

    private static final class Session {
        final BlockPos pos;
        final String dimension;
        ScreenView sent;
        long second;
        int actions;
        /** The relay's key was asked for and not put away again. */
        boolean showKey;

        Session(BlockPos pos, String dimension) {
            this.pos = pos;
            this.dimension = dimension;
        }
    }

    private final NetworkService service;
    private final Map<UUID, Session> sessions = new HashMap<>();

    public Screens(NetworkService service) {
        this.service = service;
    }

    public static boolean handles(DeviceType type) {
        return type == DeviceType.ROUTER || type == DeviceType.SWITCH || type == DeviceType.ACCESS_POINT
                || type == DeviceType.TOWER || type == DeviceType.BACKBONE || type == DeviceType.NIC
                || type == DeviceType.TAP || type == DeviceType.RELAY;
    }

    private DeviceBlockEntity entity(ServerPlayer player, BlockPos pos) {
        var level = player.serverLevel();
        if (!level.isLoaded(pos) || player.position().distanceToSqr(pos.getCenter()) > Permissions.REACH * Permissions.REACH) {
            return null;
        }
        return level.getBlockEntity(pos) instanceof DeviceBlockEntity entity && handles(entity.type()) ? entity : null;
    }

    /** A name and a password, which screens of nodes have alike. */
    public static Result shared(NetworkService service, NodePos node, ScreenAction action) {
        if (action instanceof ScreenAction.SetName || action instanceof ScreenAction.SetPassword) {
            return SwitchScreen.act(service, node, action);
        }
        return Result.refused("invalid");
    }

    /** The names of other devices as this player may know them. */
    private java.util.function.Function<dev.trunkline.core.graph.NodePos, String> names(ServerPlayer player) {
        return at -> dev.trunkline.mod.device.DeviceNames.seen(service, player, at);
    }

    private ScreenView view(ServerPlayer player, BlockPos pos, DeviceBlockEntity entity) {
        var node = Positions.node(player.level(), pos);
        boolean manage = Permissions.canManage(service, player, node);
        if (entity.type() == DeviceType.ROUTER && Access.may(service, player, node) == Access.Level.HOME) {
            return RouterScreen.homeView(service, pos, node, names(player));
        }
        return switch (entity.type()) {
            case ROUTER -> RouterScreen.view(service, pos, node, manage, names(player));
            case ACCESS_POINT, TOWER -> RadioScreen.view(service, pos, node, manage, names(player));
            case BACKBONE -> BackboneScreen.view(service, player, pos, node, manage);
            case NIC -> NicScreen.view(service, pos, node, manage);
            case TAP -> TapScreen.view(service, pos, node, (CableTapBlockEntity) entity, manage);
            case RELAY -> {
                var session = sessions.get(player.getUUID());
                yield RelayScreen.view(service, pos, node, (NetworkRelayBlockEntity) entity, manage,
                        session != null && session.showKey);
            }
            default -> SwitchScreen.view(service, pos, node, manage, names(player));
        };
    }

    /** Opens the screen of the router or switch at {@code pos}; without permission it is read-only. */
    public ScreenView open(ServerPlayer player, BlockPos pos) {
        var entity = entity(player, pos);
        if (entity == null || service.engine() == null) return null;
        var again = (Runnable) () -> open(player, pos.immutable());
        if (entity.type() == DeviceType.ROUTER ? Access.gateHome(service, player, pos, again)
                : Access.gate(service, player, pos, again)) {
            sessions.remove(player.getUUID());
            return null;
        }
        var session = new Session(pos.immutable(), player.level().dimension().location().toString());
        sessions.put(player.getUUID(), session);
        send(player, session, view(player, pos, entity), true);
        return session.sent;
    }

    /** What the screen the player has open shows, or null. */
    public ScreenView current(ServerPlayer player) {
        var session = sessions.get(player.getUUID());
        return session == null ? null : session.sent;
    }

    public void close(ServerPlayer player) {
        sessions.remove(player.getUUID());
    }

    private void send(ServerPlayer player, Session session, ScreenView view, boolean open) {
        session.sent = view;
        ControlPackets.send(service, player, session.pos);
        if (Platform.get().canSend(player, ScreenPackets.State.TYPE)) {
            Platform.get().send(player, new ScreenPackets.State(open, view));
        }
    }

    private void answer(ServerPlayer player, Result result, boolean close) {
        if (Platform.get().canSend(player, ScreenPackets.Answer.TYPE)) {
            Platform.get().send(player,
                    new ScreenPackets.Answer(result.ok(), close, result.key(), result.detail()));
        }
    }

    /** Open screens follow what changes by itself: cables, computers, traffic. */
    public void tick() {
        if (sessions.isEmpty() || service.server().getTickCount() % UPDATE_TICKS != 0) return;
        for (var entry : new ArrayList<>(sessions.entrySet())) {
            var player = service.server().getPlayerList().getPlayer(entry.getKey());
            var session = entry.getValue();
            if (player == null) {
                sessions.remove(entry.getKey());
                continue;
            }
            var entity = player.level().dimension().location().toString().equals(session.dimension)
                    ? entity(player, session.pos) : null;
            if (entity == null) {
                sessions.remove(entry.getKey());
                answer(player, Result.refused("out_of_reach"), true);
                continue;
            }
            // A password set while the screen was open: nothing more of the device goes out.
            if (lock(player, session.pos)) continue;
            var view = view(player, session.pos, entity);
            if (!view.equals(session.sent)) send(player, session, view, false);
        }
    }

    /** Replaces the screen by the locked one if the player has no right to see it any more. */
    private boolean lock(ServerPlayer player, BlockPos pos) {
        var entity = entity(player, pos);
        Runnable again = () -> open(player, pos);
        if (!(entity != null && entity.type() == DeviceType.ROUTER ? Access.gateHome(service, player, pos, again)
                : Access.gate(service, player, pos, again))) {
            return false;
        }
        sessions.remove(player.getUUID());
        return true;
    }

    /** An action from a client. Nothing in it is trusted. */
    public Result act(ServerPlayer player, BlockPos pos, int revision, ScreenAction action) {
        var session = sessions.get(player.getUUID());
        boolean current = session != null && session.pos.equals(pos)
                && session.dimension.equals(player.level().dimension().location().toString());
        if (action instanceof ScreenAction.Close) {
            // A screen which was replaced says goodbye late: that must not end its successor's session.
            if (current) sessions.remove(player.getUUID());
            return new Result(true, "", "");
        }
        if (!current) {
            var result = Result.refused("no_screen");
            answer(player, result, false);
            return result;
        }
        long second = service.server().getTickCount() / 20;
        if (session.second != second) {
            session.second = second;
            session.actions = 0;
        }
        if (++session.actions > ACTIONS_PER_SECOND) {
            var result = Result.refused("too_fast");
            answer(player, result, false);
            return result;
        }
        var entity = entity(player, pos);
        if (entity == null) {
            sessions.remove(player.getUUID());
            var result = Result.refused("out_of_reach");
            answer(player, result, true);
            return result;
        }
        var node = Positions.node(player.level(), pos);
        if (action instanceof ScreenAction.LockNow) Access.lockNow(service, player, node);
        if (lock(player, pos)) return new Result(true, "", "");
        if (action instanceof ScreenAction.LockNow) return new Result(true, "", "");
        Result result;
        try {
            var level = Access.may(service, player, node);
            boolean home = level == Access.Level.HOME && entity.type() == DeviceType.ROUTER;
            if (level != Access.Level.MANAGE && !(home && RouterScreen.homeMay(service, node, action))
                    || action instanceof ScreenAction.SetManaged && !ControlPackets.owns(service, player, node)) {
                result = Result.refused("denied");
            } else if (revision != view(player, pos, entity).revision()) {
                result = Result.refused("stale");
            } else {
                result = switch (entity.type()) {
                    case ROUTER -> RouterScreen.act(service, node, action);
                    case ACCESS_POINT, TOWER -> RadioScreen.act(service, node, action);
                    case BACKBONE -> BackboneScreen.act(service, player, node, action);
                    case NIC -> NicScreen.act(service, node, action);
                    case TAP -> TapScreen.act(service, node, (CableTapBlockEntity) entity, action);
                    case RELAY -> {
                        if (action instanceof ScreenAction.RelayShowKey) session.showKey = true;
                        if (action instanceof ScreenAction.RelayHideKey) session.showKey = false;
                        yield RelayScreen.act(service, node, (NetworkRelayBlockEntity) entity, action);
                    }
                    default -> SwitchScreen.act(service, node, action);
                };
            }
            if (result.ok()) dev.trunkline.mod.peripheral.DeviceWatch.changedBy(node, "player");
            // Only a change which happened counts as typing the password: a refused one proves nothing.
            if (result.ok() && action instanceof ScreenAction.SetPassword) Unlocks.setBy(service, player, node);
            if (result.ok() && home && action instanceof ScreenAction.SetHomePassword) {
                Unlocks.setHomeBy(service, player, node);
            }
        } catch (NetException e) {
            result = new Result(false, "gui.trunkline.error.detail", e.getMessage());
        } catch (IllegalArgumentException e) {
            result = Result.refused("invalid");
        }
        send(player, session, view(player, pos, entity), false);
        answer(player, result, false);
        return result;
    }
}
