package dev.trunkline.mod.gui.services;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.block.DeviceBlock;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.gui.Unlocks;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.platform.Platform;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;

/**
 * The registry, rack and analyzer screens, decided entirely on the server. Every action is checked again: same
 * screen, within reach, block still there, still allowed, not too often, and based on the state as it is now.
 * Server thread only.
 */
public final class ServiceScreens {
    private static final int ACTIONS_PER_SECOND = 20;
    private static final int UPDATE_TICKS = 10;

    /** The outcome of an action, as a translation key. */
    public record Result(boolean ok, String key) {
        static Result done(String key) {
            return new Result(true, key.isEmpty() ? "" : "gui.trunkline.toast." + key);
        }

        static Result refused(String key) {
            return new Result(false, "gui.trunkline.error." + key);
        }
    }

    enum Kind {
        REGISTRY, RACK, REPORT, SURVEY
    }

    static final class Session {
        final Kind kind;
        final BlockPos pos;
        final String dimension;
        ServiceView sent;
        String query = "";
        String deleted = "";
        BooleanSupplier restore;
        long second;
        int actions;

        Session(Kind kind, BlockPos pos, String dimension) {
            this.kind = kind;
            this.pos = pos;
            this.dimension = dimension;
        }
    }

    private static ServiceScreens current;

    private final NetworkService service;
    private final Map<UUID, Session> sessions = new HashMap<>();

    private ServiceScreens(NetworkService service) {
        this.service = service;
    }

    public static ServiceScreens of(NetworkService service) {
        if (current == null || current.service != service) current = new ServiceScreens(service);
        return current;
    }

    public static boolean handles(DeviceType type) {
        return type == DeviceType.REGISTRY || type == DeviceType.RACK;
    }

    /** Whether the player's client can show these screens at all. */
    public static boolean canShow(ServerPlayer player) {
        return Platform.get().canSend(player, ServicePackets.State.TYPE);
    }

    private static boolean near(ServerPlayer player, BlockPos pos) {
        return player.serverLevel().isLoaded(pos)
                && player.position().distanceToSqr(pos.getCenter()) <= Permissions.REACH * Permissions.REACH;
    }

    /** Whether what the session is about is still there and within reach. */
    private boolean valid(ServerPlayer player, Session session) {
        if (!player.level().dimension().location().toString().equals(session.dimension)) return false;
        if (session.kind == Kind.SURVEY) return true;
        if (!near(player, session.pos)) return false;
        var level = player.serverLevel();
        if (session.kind == Kind.REPORT) {
            var block = level.getBlockState(session.pos).getBlock();
            return block instanceof NetworkBlock || block instanceof DeviceBlock;
        }
        return level.getBlockEntity(session.pos) instanceof DeviceBlockEntity entity
                && entity.type() == (session.kind == Kind.REGISTRY ? DeviceType.REGISTRY : DeviceType.RACK);
    }

    private ServiceView view(ServerPlayer player, Session session) {
        var node = Positions.node(player.level(), session.pos);
        return switch (session.kind) {
            case REGISTRY -> RegistryScreen.view(service, player, session, node);
            case RACK -> RackScreen.view(service, player, session.pos, node);
            case REPORT -> PathReport.device(service, player, session.pos, node);
            case SURVEY -> PathReport.survey(service, player, session.pos);
        };
    }

    private ServiceView start(ServerPlayer player, Kind kind, BlockPos pos) {
        if (service.engine() == null) return null;
        var session = new Session(kind, pos.immutable(), player.level().dimension().location().toString());
        if (!valid(player, session)) return null;
        // Only one screen at a time: the others forget this player.
        service.screens().close(player);
        sessions.remove(player.getUUID());
        if (kind != Kind.SURVEY && Access.gate(service, player, pos, () -> start(player, kind, pos.immutable()))) {
            return null;
        }
        sessions.put(player.getUUID(), session);
        send(player, session, view(player, session), true);
        return session.sent;
    }

    /** Opens the screen of the registry node or rack at {@code pos}; without permission it is read-only. */
    public ServiceView open(ServerPlayer player, BlockPos pos) {
        if (!(player.serverLevel().getBlockEntity(pos) instanceof DeviceBlockEntity entity)
                || !handles(entity.type())) {
            return null;
        }
        return start(player, entity.type() == DeviceType.REGISTRY ? Kind.REGISTRY : Kind.RACK, pos);
    }

    /** The analyzer used on a block of the network. */
    public ServiceView report(ServerPlayer player, BlockPos pos) {
        return start(player, Kind.REPORT, pos);
    }

    /** The analyzer used in the air. */
    public ServiceView survey(ServerPlayer player) {
        return start(player, Kind.SURVEY, player.blockPosition());
    }

    public ServiceView current(ServerPlayer player) {
        var session = sessions.get(player.getUUID());
        return session == null ? null : session.sent;
    }

    public void close(ServerPlayer player) {
        sessions.remove(player.getUUID());
    }

    private void send(ServerPlayer player, Session session, ServiceView view, boolean open) {
        session.sent = view;
        dev.trunkline.mod.gui.ControlPackets.send(service, player, session.pos);
        if (canShow(player)) Platform.get().send(player, new ServicePackets.State(open, view));
    }

    private Result answer(ServerPlayer player, Result result, boolean close) {
        if (Platform.get().canSend(player, ServicePackets.Answer.TYPE)) {
            Platform.get().send(player, new ServicePackets.Answer(result.ok(), close, result.key()));
        }
        return result;
    }

    void tick() {
        if (sessions.isEmpty() || service.server().getTickCount() % UPDATE_TICKS != 0) return;
        for (var entry : new ArrayList<>(sessions.entrySet())) {
            var player = service.server().getPlayerList().getPlayer(entry.getKey());
            var session = entry.getValue();
            if (player == null) {
                sessions.remove(entry.getKey());
            } else if (!valid(player, session)) {
                sessions.remove(entry.getKey());
                answer(player, Result.refused("out_of_reach"), true);
            } else if (session.kind == Kind.SURVEY || !lock(player, session)) {
                var view = view(player, session);
                if (!view.equals(session.sent)) send(player, session, view, false);
            }
        }
    }

    /** Replaces the screen by the locked one if the player has no right to see it any more. */
    private boolean lock(ServerPlayer player, Session session) {
        if (!Access.gate(service, player, session.pos, () -> start(player, session.kind, session.pos))) return false;
        sessions.remove(player.getUUID());
        return true;
    }

    /** An action from a client. Nothing in it is trusted. */
    public Result act(ServerPlayer player, BlockPos pos, int revision, ServiceAction action) {
        var session = sessions.get(player.getUUID());
        boolean ours = session != null && session.pos.equals(pos)
                && session.dimension.equals(player.level().dimension().location().toString());
        if (action instanceof ServiceAction.Close) {
            if (ours) sessions.remove(player.getUUID());
            return Result.done("");
        }
        if (!ours) return answer(player, Result.refused("no_screen"), false);
        long second = service.server().getTickCount() / 20;
        if (session.second != second) {
            session.second = second;
            session.actions = 0;
        }
        if (++session.actions > ACTIONS_PER_SECOND) return answer(player, Result.refused("too_fast"), false);
        if (!valid(player, session)) {
            sessions.remove(player.getUUID());
            return answer(player, Result.refused("out_of_reach"), true);
        }
        if (session.kind != Kind.SURVEY) {
            if (action instanceof ServiceAction.LockNow) {
                Access.lockNow(service, player, Positions.node(player.level(), pos));
            }
            if (lock(player, session)) return Result.done("");
        }
        if (action instanceof ServiceAction.LockNow) return Result.done("");
        Result result;
        try {
            var node = Positions.node(player.level(), pos);
            // Looking a name up changes nothing, so it is neither restricted nor ever stale.
            if (action instanceof ServiceAction.Search search && session.kind == Kind.REGISTRY) {
                result = RegistryScreen.search(session, search.name());
            } else if (!Permissions.canManage(service, player, node)) {
                result = Result.refused("denied");
            } else if (!(action instanceof ServiceAction.RestoreDomain) && revision != view(player, session).revision()) {
                result = Result.refused("stale");
            } else {
                result = switch (session.kind) {
                    case REGISTRY -> RegistryScreen.act(service, player, session, node, action);
                    case RACK -> RackScreen.act(service, player, node, action);
                    default -> Result.refused("invalid");
                };
            }
            if (result.ok() && action instanceof ServiceAction.SetPassword) Unlocks.setBy(service, player, node);
        } catch (NetException e) {
            result = Result.refused("invalid");
        }
        send(player, session, view(player, session), false);
        return answer(player, result, false);
    }
}
