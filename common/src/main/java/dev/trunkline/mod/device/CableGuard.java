package dev.trunkline.mod.device;

import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.mod.block.CableBlock;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.block.PatchCableBlock;
import dev.trunkline.mod.block.TowerMastBlock;
import dev.trunkline.mod.net.CablePackets;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.mod.net.TreeNbt;
import dev.trunkline.platform.Platform;
import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Protected cables (cables contract, section 5): a cable is protected while it is joined, through cables, to a
 * protected device of the player who placed it. Nobody else but operators and creative mode breaks, dyes, replaces,
 * pushes or blows it up, or newly joins anything to it. The server decides; a client only remembers for a moment
 * what it was told, so that it does not show a cable as broken which then comes back.
 */
public final class CableGuard {
    /** How long a client keeps what it was told; every further try tells it again. */
    private static final long REMEMBER_MILLIS = 2000;

    private static final ConcurrentHashMap<BlockPos, Long> REFUSED = new ConcurrentHashMap<>();

    private CableGuard() {
    }

    private static NetEngine engine(BlockGetter level) {
        var service = NetworkService.current();
        return level instanceof ServerLevel && service != null ? service.engine() : null;
    }

    private static boolean exempt(Player player) {
        return player.isCreative() || player.hasPermissions(2);
    }

    private static boolean foreign(Player player, String owner) {
        return !owner.isEmpty() && !exempt(player) && !owner.equals(player.getUUID().toString());
    }

    private static boolean isCable(BlockState state) {
        return state.getBlock() instanceof CableBlock || state.getBlock() instanceof PatchCableBlock;
    }

    private static boolean mast(BlockState state) {
        return state.getBlock() instanceof TowerMastBlock;
    }

    /** Whether the block is a mast on a protected tower which the player may not touch; null player: nobody may. */
    private static boolean guardedMast(NetEngine engine, Player player, ServerLevel level, BlockPos pos) {
        if (!mast(level.getBlockState(pos))) return false;
        var owner = engine.protectedTower(Positions.node(level, pos));
        return owner != null && (player == null || !exempt(player) && !owner.equals(player.getUUID().toString()));
    }

    /** The owner of the protected cable which breaking here would take, when the player may not; or "". */
    private static String breaks(NetEngine engine, Player player, ServerLevel level, BlockPos pos) {
        var state = level.getBlockState(pos);
        if (state.getBlock() instanceof CableBlock) {
            var owner = engine.cableProtected(Positions.node(level, pos), -1);
            if (foreign(player, owner)) return owner;
        } else if (state.getBlock() instanceof PatchCableBlock) {
            var node = Positions.node(level, pos);
            // Of several pieces only the one looked at is broken.
            var aimed = PatchCableBlock.count(state) > 1 ? PatchCableBlock.aimed(player, level, pos, state) : null;
            var owner = aimed != null ? engine.cableProtected(node, aimed.ordinal()) : engine.cableProtected(node);
            if (foreign(player, owner)) return owner;
        }
        var holds = holds(engine, level, pos);
        return foreign(player, holds) ? holds : "";
    }

    /** The owner of a protected patch cable which lies on the block at {@code pos}, or "". */
    private static String holds(NetEngine engine, ServerLevel level, BlockPos pos) {
        for (var direction : Direction.values()) {
            var beside = pos.relative(direction);
            if (!level.isLoaded(beside)) continue;
            var side = direction.getOpposite();
            if (!PatchCableBlock.has(level.getBlockState(beside), side)) continue;
            var owner = engine.cableProtected(Positions.node(level, beside), side.ordinal());
            if (!owner.isEmpty()) return owner;
        }
        return "";
    }

    /**
     * Whether what is at {@code pos} stays whatever nobody in particular does to it: an explosion, a piston or
     * flowing water. It is a protected cable, or holds up a protected patch cable.
     */
    public static boolean keeps(BlockGetter level, BlockPos pos) {
        var engine = engine(level);
        if (engine == null) return false;
        var world = (ServerLevel) level;
        return guardedMast(engine, null, world, pos) || isCable(world.getBlockState(pos)) && !engine.cableProtected(Positions.node(world, pos)).isEmpty()
                || !holds(engine, world, pos).isEmpty();
    }

    /** As {@link #keeps}, for a thick cable or mast only, which water and lava would wash away. */
    public static boolean keepsFromFluid(BlockGetter level, BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof CableBlock) && !mast(state)) return false;
        var engine = engine(level);
        if (engine == null) return false;
        var world = (ServerLevel) level;
        return guardedMast(engine, null, world, pos)
                || !engine.cableProtected(Positions.node(world, pos)).isEmpty();
    }

    /** Whether a bucket may not be emptied into this cable; says so and gives the client its bucket back. */
    public static boolean stopsBucket(Player player, Level level, BlockPos pos) {
        var engine = engine(level);
        if (engine == null) return false;
        if (guardedMast(engine, player, (ServerLevel) level, pos)) {
            if (player instanceof ServerPlayer server) {
                player.displayClientMessage(Component.translatable("gui.trunkline.device.protected"), true);
                server.containerMenu.sendAllDataToRemote();
            }
            return true;
        }
        if (!(level.getBlockState(pos).getBlock() instanceof CableBlock)) return false;
        var owner = engine.cableProtected(Positions.node(level, pos));
        if (owner.isEmpty() || player != null && !foreign(player, owner)) return false;
        if (player instanceof ServerPlayer server) {
            tell(player, "protected", owner);
            server.containerMenu.sendAllDataToRemote();
        }
        return true;
    }

    /**
     * Whether a piston moving this cable would push it against a protected cable which is not its owner's, so
     * that they join.
     */
    public static boolean pushJoins(Level level, BlockPos pos, BlockState state, Direction movement) {
        var engine = engine(level);
        if (engine == null || !level.getBlockState(pos).is(state.getBlock())) return false;
        // Nor is a mast pushed onto a protected tower.
        if (mast(state)) {
            return engine.protectedTower(Positions.node(level, pos.relative(movement).below())) != null;
        }
        if (!isCable(state)) return false;
        var at = Positions.node(level, pos);
        var stored = engine.node(at);
        if (stored == null) return false;
        var to = Positions.node(level, pos.relative(movement));
        var moved = new NodeSpec(to, stored.kind(), stored.medium(), stored.faceMask(), stored.attributes());
        var owner = engine.cableOwner(at);
        return !engine.cableForeign(moved, owner).isEmpty();
    }

    /** From the loaders' block break event: true keeps the block and tells the player why. */
    public static boolean stopsBreak(Player player, Level level, BlockPos pos) {
        var engine = engine(level);
        if (engine == null) return false;
        if (guardedMast(engine, player, (ServerLevel) level, pos)) {
            player.displayClientMessage(Component.translatable("gui.trunkline.device.protected"), true);
            return true;
        }
        var owner = breaks(engine, player, (ServerLevel) level, pos);
        if (owner.isEmpty()) return false;
        tell(player, isCable(level.getBlockState(pos)) ? "protected" : "holds", owner);
        return true;
    }

    /**
     * Whether the player gets no mining progress here. On the server, which also tells the client; on the client,
     * what the server told it.
     */
    public static boolean refusesProgress(Player player, BlockGetter level, BlockPos pos) {
        if (level instanceof Level world && world.isClientSide) {
            var until = REFUSED.get(pos);
            if (until == null) return false;
            if (System.currentTimeMillis() < until) return true;
            REFUSED.remove(pos);
            return false;
        }
        if (!(player instanceof ServerPlayer server) || !stopsBreak(player, (Level) level, pos)) return false;
        // A machine's stand-in player has no client to tell.
        if (Platform.get().canSend(server, CablePackets.Refused.TYPE)) {
            Platform.get().send(server, new CablePackets.Refused(pos.immutable()));
        }
        return true;
    }

    /** The client was told that it may not break what is there. */
    public static void refusedHere(BlockPos pos) {
        var now = System.currentTimeMillis();
        REFUSED.values().removeIf(until -> until <= now);
        REFUSED.put(pos.immutable(), now + REMEMBER_MILLIS);
    }

    /**
     * Whether {@code player} putting {@code state} at {@code pos}, placed, dyed or turned, would join or replace
     * somebody's protected cable; says so. A home router may always be joined.
     */
    public static boolean stopsJoin(Player player, Level level, BlockPos pos, BlockState state) {
        var engine = engine(level);
        if (engine == null || exempt(player) || !(state.getBlock() instanceof NetworkBlock block)) return false;
        if (mast(state)) {
            var tower = engine.protectedTower(Positions.node(level, pos.below()));
            if (tower == null || tower.equals(player.getUUID().toString())) return false;
            player.displayClientMessage(Component.translatable("block.trunkline.tower_mast.protected")
                    .withStyle(ChatFormatting.RED), true);
            if (player instanceof ServerPlayer server) server.containerMenu.sendAllDataToRemote();
            return true;
        }
        var next = proposed(engine, player, (ServerLevel) level, pos, state, block);
        if (next == null) return false;
        var owner = engine.cableForeign(next, player.getUUID().toString());
        if (owner.isEmpty()) return false;
        tell(player, "join", owner);
        // The client took the item to be used.
        if (player instanceof ServerPlayer server) server.containerMenu.sendAllDataToRemote();
        return true;
    }

    /** The node the block would be, as the network would register it. */
    private static NodeSpec proposed(NetEngine engine, Player player, ServerLevel level, BlockPos pos,
            BlockState state, NetworkBlock block) {
        var at = Positions.node(level, pos);
        var node = block.nodeSpec(at, player.getUUID());
        if (node == null) return null;
        var attributes = new HashMap<>(node.attributes());
        var stored = engine.node(at);
        if (stored != null && stored.kind() == node.kind()) attributes.putAll(stored.attributes());
        if (node.kind() == NodeKind.ROUTER && stored == null) keptRole(player, level, attributes);
        block.fromState(state, attributes);
        block.fromWorld(level, pos, state, attributes);
        int faces = node.kind() == NodeKind.CABLE ? node.faceMask() : block.faces(state, node.faceMask());
        return new NodeSpec(at, node.kind(), node.medium(), faces, attributes);
    }

    /** A router which was picked up comes back with the role it had. */
    private static void keptRole(Player player, ServerLevel level, HashMap<String, String> attributes) {
        for (var stack : new net.minecraft.world.item.ItemStack[] { player.getMainHandItem(),
                player.getOffhandItem() }) {
            var pointer = stack.get(DevicePointer.TYPE);
            if (pointer == null) continue;
            var kept = DeviceVault.get(level.getServer()).parked(pointer, "router");
            if (kept == null) return;
            var pairs = TreeNbt.read(kept).getStrings("attributes");
            attributes.remove(DeviceSettings.ROLE);
            for (int i = 0; i + 1 < pairs.size(); i += 2) {
                if (pairs.get(i).equals(DeviceSettings.ROLE)) attributes.put(DeviceSettings.ROLE, pairs.get(i + 1));
            }
            return;
        }
    }

    /** What to call a player by, or "". Server thread. */
    public static String name(MinecraftServer server, String owner) {
        try {
            var id = UUID.fromString(owner);
            var online = server.getPlayerList().getPlayer(id);
            if (online != null) return online.getGameProfile().getName();
            var cache = server.getProfileCache();
            var known = cache == null ? null : cache.get(id).orElse(null);
            if (known != null) return known.getName();
        } catch (IllegalArgumentException e) {
            // An owner which is no player.
        }
        return "";
    }

    private static String shown(MinecraftServer server, String owner) {
        var name = name(server, owner);
        return name.isEmpty() ? "?" : name;
    }

    private static void tell(Player player, String key, String owner) {
        if (player.level() instanceof ServerLevel level) {
            player.displayClientMessage(Component.translatable("block.trunkline.cable." + key, shown(level.getServer(), owner))
                    .withStyle(ChatFormatting.RED), true);
        }
    }
}
