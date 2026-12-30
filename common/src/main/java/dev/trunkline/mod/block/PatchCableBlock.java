package dev.trunkline.mod.block;

import com.mojang.serialization.MapCodec;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.graph.Wires;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * A thin copper cable laid on surfaces: one block space holds a flat piece on each of up to six of its sides, and
 * each piece is a wire of its own ({@link Wires}). A piece needs a sturdy face behind it. It is placed on the side
 * the player clicked, broken one at a time, and its arms are not stored ({@link PatchShapes}).
 */
public final class PatchCableBlock extends Block implements NetworkBlock, SimpleWaterloggedBlock {
    /** The sides it lies on; down is the floor. */
    public static final SidesProperty SIDES = new SidesProperty();
    public static final BooleanProperty WATERLOGGED = BlockStateProperties.WATERLOGGED;

    private final MapCodec<PatchCableBlock> codec = simpleCodec(PatchCableBlock::new);

    /** Joining boxes is slow and shapes are asked for every frame, so each look is joined once. */
    private static final Map<List<CableShapes.Piece>, VoxelShape> SHAPES = new ConcurrentHashMap<>();
    private static final int MAX_SHAPES = 4096;

    /** What stays of a block of which a player is breaking one piece, from before its removal until after. */
    private record Rest(LevelAccessor level, BlockPos pos, BlockState state, String owner) {
    }

    private static final ThreadLocal<Rest> REST = new ThreadLocal<>();

    public PatchCableBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(SIDES, bit(Direction.DOWN)).setValue(WATERLOGGED, false)
                .setValue(CableColour.PROPERTY, CableColour.NONE));
    }

    @Override
    protected MapCodec<PatchCableBlock> codec() {
        return codec;
    }

    // ---- sides ----

    private static int bit(Direction side) {
        return 1 << side.ordinal();
    }

    /** Whether the state is a patch cable with a piece on that side. */
    public static boolean has(BlockState state, Direction side) {
        return state.hasProperty(SIDES) && (state.getValue(SIDES) & bit(side)) != 0;
    }

    public static int count(BlockState state) {
        return Integer.bitCount(state.getValue(SIDES));
    }

    /** The default state with pieces on these sides. */
    public BlockState on(Direction... sides) {
        int mask = 0;
        for (var side : sides) mask |= bit(side);
        return defaultBlockState().setValue(SIDES, mask);
    }

    /** The state with the piece on that side taken away; of the last piece there is nothing left. */
    public static BlockState without(BlockState state, Direction side) {
        int left = state.getValue(SIDES) & ~bit(side);
        if (left != 0) return state.setValue(SIDES, left);
        return state.getFluidState().createLegacyBlock();
    }

    private static boolean supports(BlockGetter level, BlockPos pos, Direction side) {
        var behind = pos.relative(side);
        return level.getBlockState(behind).isFaceSturdy(level, behind, side.getOpposite());
    }

    // ---- the network ----

    @Override
    public NodeSpec nodeSpec(NodePos pos, UUID owner) {
        return NodeSpec.cable(pos, Medium.COPPER);
    }

    @Override
    public void fromState(BlockState state, Map<String, String> attributes) {
        CableColour.describe(state, attributes);
        attributes.put(Wires.SIDES, Integer.toString(state.getValue(SIDES)));
    }

    @Override
    public void fromWorld(BlockGetter level, BlockPos pos, BlockState state, Map<String, String> attributes) {
        var stored = attributes.getOrDefault(Wires.FULL, "");
        int old = stored.isEmpty() ? 0 : Integer.parseInt(stored);
        int full = 0;
        for (var direction : Direction.values()) {
            var beside = pos.relative(direction);
            // A chunk is not loaded to find out: what was known of it stands.
            if (level instanceof Level world && !world.isLoaded(beside)) {
                full |= old & bit(direction);
            } else if (level.getBlockState(beside).isCollisionShapeFullBlock(level, beside)) {
                full |= bit(direction);
            }
        }
        if (full == 0) attributes.remove(Wires.FULL);
        else attributes.put(Wires.FULL, Integer.toString(full));
    }

    /** A thick cable beside it draws towards it only if a piece there runs towards that face. */
    @Override
    public boolean takesCable(BlockState state, Direction face) {
        return (state.getValue(SIDES) & ~(bit(face) | bit(face.getOpposite()))) != 0;
    }

    private static void registered(Level level, BlockPos pos, Block block) {
        var service = NetworkService.current();
        if (service != null && level instanceof ServerLevel server) service.blockPlaced(server, pos, (NetworkBlock) block, null);
    }

    // ---- shape and aim ----

    private static VoxelShape shape(List<CableShapes.Piece> pieces) {
        var known = SHAPES.get(pieces);
        if (known != null) return known;
        // There are few different looks in a world; the bound only stops a contrived one from holding memory.
        if (SHAPES.size() >= MAX_SHAPES) SHAPES.clear();
        return SHAPES.computeIfAbsent(pieces, PatchCableBlock::join);
    }

    /** A wire is one pixel flat; to aim at, each box is a pixel more on every side. */
    private static VoxelShape join(List<CableShapes.Piece> pieces) {
        var shape = Shapes.empty();
        for (var piece : pieces) {
            var b = piece.box().inflate(1).intersect(CableShapes.BLOCK);
            if (b.getXsize() > 0 && b.getYsize() > 0 && b.getZsize() > 0) {
                shape = Shapes.or(shape, Block.box(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ));
            }
        }
        return shape;
    }

    /** The outline of one piece. */
    public static VoxelShape outline(BlockGetter level, BlockPos pos, BlockState state, Direction side) {
        var pieces = PatchShapes.bySide(level, pos, state).get(side);
        return pieces == null ? Shapes.empty() : shape(pieces);
    }

    /**
     * The piece a player looks at: the one the line of sight meets first, or where it meets none (the server may be
     * a moment behind the player's head) the one it passes closest to. Null when there is no piece.
     */
    public static Direction aimed(Player player, BlockGetter level, BlockPos pos, BlockState state) {
        var from = player.getEyePosition();
        var to = from.add(player.getViewVector(1).scale(player.blockInteractionRange() + 2));
        Direction best = null;
        double nearest = Double.MAX_VALUE;
        for (var side : PatchShapes.bySide(level, pos, state).entrySet()) {
            var shape = shape(side.getValue());
            var hit = shape.clip(from, to, pos);
            double distance = hit != null ? hit.getLocation().distanceTo(from)
                    : 1000 + distance(shape, pos, from, to);
            if (distance < nearest) {
                nearest = distance;
                best = side.getKey();
            }
        }
        return best;
    }

    private static double distance(VoxelShape shape, BlockPos pos, Vec3 from, Vec3 to) {
        var centre = shape.bounds().getCenter().add(pos.getX(), pos.getY(), pos.getZ());
        var line = to.subtract(from).normalize();
        double along = Math.max(0, centre.subtract(from).dot(line));
        return from.add(line.scale(along)).distanceTo(centre);
    }

    /** The piece at a point of the block's outline, or the nearest to it. */
    private static Direction pieceAt(BlockGetter level, BlockPos pos, BlockState state, Vec3 point) {
        Direction best = null;
        double nearest = Double.MAX_VALUE;
        var local = point.subtract(pos.getX(), pos.getY(), pos.getZ());
        for (var side : PatchShapes.bySide(level, pos, state).entrySet()) {
            for (var box : shape(side.getValue()).toAabbs()) {
                double distance = box.distanceToSqr(local);
                if (distance < nearest) {
                    nearest = distance;
                    best = side.getKey();
                }
            }
        }
        return best;
    }

    /** Per piece: a player is shown, and hits, only the one looked at. */
    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        var sides = PatchShapes.bySide(level, pos, state);
        if (sides.size() > 1 && context instanceof EntityCollisionContext entity
                && entity.getEntity() instanceof Player player) {
            var side = aimed(player, level, pos, state);
            if (side != null && sides.containsKey(side)) return shape(sides.get(side));
        }
        var all = Shapes.empty();
        for (var pieces : sides.values()) all = Shapes.or(all, shape(pieces));
        return all;
    }

    /** Light passes; without this the light engine would work out the shape, from its own thread. */
    @Override
    protected boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) {
        return !state.getValue(WATERLOGGED);
    }

    // ---- placing ----

    /** A placement moved from the wire which was clicked to the space the wire is to go on in. */
    private static final class Onward extends BlockPlaceContext {
        private final CableColour colour;

        Onward(Level level, Player player, InteractionHand hand, ItemStack stack, BlockHitResult hit,
                CableColour colour) {
            super(level, player, hand, stack, hit);
            this.colour = colour;
            replaceClicked = true;
        }
    }

    /**
     * A click on a wire counts as a click on the surface it lies on: the next piece goes on that same side, one
     * space on in the direction of the arm clicked. Null when nothing can be placed so.
     */
    public BlockPlaceContext placement(BlockPlaceContext context) {
        if (context.replacingClickedOnBlock()) return context;
        var level = context.getLevel();
        var face = context.getClickedFace();
        var clicked = context.getClickedPos().relative(face.getOpposite());
        var state = level.getBlockState(clicked);
        if (!state.is(this)) return context;
        var side = pieceAt(level, clicked, state, context.getClickLocation());
        if (side == null) return null;
        var toward = face.getAxis() != side.getAxis() ? face : null;
        if (toward == null) {
            var from = context.getClickLocation().subtract(Vec3.atCenterOf(clicked));
            double far = 1.5 / 16;
            for (var direction : Direction.values()) {
                double reach = from.x * direction.getStepX() + from.y * direction.getStepY()
                        + from.z * direction.getStepZ();
                if (direction.getAxis() != side.getAxis() && reach > far) {
                    far = reach;
                    toward = direction;
                }
            }
        }
        if (toward == null || context.getPlayer() == null) return null;
        var target = clicked.relative(toward);
        var there = level.getBlockState(target);
        if (there.is(this) ? has(there, side) : !there.canBeReplaced()) return null;
        var hit = new BlockHitResult(Vec3.atCenterOf(target), side.getOpposite(), target, false);
        return new Onward(level, context.getPlayer(), context.getHand(), context.getItemInHand(), hit,
                CableColour.of(state));
    }

    /** More patch cable goes into a block which has some, on a side still free; nothing else replaces it. */
    @Override
    protected boolean canBeReplaced(BlockState state, BlockPlaceContext context) {
        if (!context.getItemInHand().is(asItem())) return false;
        // A click on the wire itself, which {@link #placement} deals with.
        if (!(context instanceof Onward) && context.replacingClickedOnBlock()) return false;
        return !has(state, context.getClickedFace().getOpposite());
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        var level = context.getLevel();
        var pos = context.getClickedPos();
        var side = context.getClickedFace().getOpposite();
        if (!supports(level, pos, side)) return null;
        var colour = context instanceof Onward onward ? onward.colour : CableBlock.taken(context);
        var there = level.getBlockState(pos);
        if (there.is(this)) {
            if (has(there, side) || colour != CableColour.NONE && colour != CableColour.of(there)) return null;
            return there.setValue(SIDES, there.getValue(SIDES) | bit(side));
        }
        return on(side).setValue(WATERLOGGED, level.getFluidState(pos).getType() == Fluids.WATER)
                .setValue(CableColour.PROPERTY, colour);
    }

    // ---- breaking ----

    /** A player breaks the piece looked at. The game removes the block whole; {@link #destroy} puts the rest back. */
    @Override
    public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        REST.remove();
        var now = level.getBlockState(pos);
        if (now.is(this) && count(now) > 1) {
            var side = aimed(player, level, pos, now);
            var service = NetworkService.current();
            var owner = service == null || service.engine() == null || level.isClientSide ? ""
                    : service.engine().cableOwner(Positions.node(level, pos));
            REST.set(new Rest(level, pos.immutable(), without(now, side), owner));
            state = now.setValue(SIDES, bit(side));
        }
        // What is returned is what drops: the one piece.
        return super.playerWillDestroy(level, pos, state, player);
    }

    @Override
    public void destroy(LevelAccessor level, BlockPos pos, BlockState state) {
        var rest = REST.get();
        if (rest != null && rest.level() == level && rest.pos().equals(pos)) {
            REST.remove();
            level.setBlock(pos, rest.state(), Block.UPDATE_ALL);
            // What stays is still whoever's it was.
            var service = NetworkService.current();
            if (!rest.owner().isEmpty() && service != null && level instanceof ServerLevel server) {
                service.engine().setCableOwner(Positions.node(server, pos), rest.owner());
            }
        }
    }

    /** Whoever places the first piece of a block space owns what is in it. */
    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        var service = NetworkService.current();
        if (service != null && service.engine() != null && level instanceof ServerLevel server
                && placer instanceof Player player && level.getBlockState(pos).is(this)
                && count(level.getBlockState(pos)) == 1) {
            registered(level, pos, this);
            service.engine().setCableOwner(Positions.node(server, pos), player.getUUID().toString());
        }
    }

    /** One item for each piece. */
    @Override
    protected List<ItemStack> getDrops(BlockState state, LootParams.Builder params) {
        var drops = super.getDrops(state, params);
        for (var stack : drops) stack.setCount(stack.getCount() * count(state));
        return drops;
    }

    /** A piece whose surface goes falls off. */
    @Override
    protected BlockState updateShape(BlockState state, Direction direction, BlockState neighbour, LevelAccessor level,
            BlockPos pos, BlockPos neighbourPos) {
        if (state.getValue(WATERLOGGED)) level.scheduleTick(pos, Fluids.WATER, Fluids.WATER.getTickDelay(level));
        boolean standing = level instanceof Level world && world.getBlockState(pos) == state;
        if (has(state, direction) && !supports(level, pos, direction)) {
            var left = without(state, direction);
            // Turned to air, the game drops it by itself.
            if (standing && !left.isAir()) popResource((Level) level, pos, new ItemStack(this));
            return left;
        }
        // Whether the space beside is a full block says whether wires go round there.
        if (standing) registered((Level) level, pos, this);
        return state;
    }

    @Override
    protected FluidState getFluidState(BlockState state) {
        return state.getValue(WATERLOGGED) ? Fluids.WATER.getSource(false) : super.getFluidState(state);
    }

    private static BlockState turned(BlockState state, java.util.function.UnaryOperator<Direction> turn) {
        int mask = 0;
        for (var side : Direction.values()) {
            if (has(state, side)) mask |= bit(turn.apply(side));
        }
        return state.setValue(SIDES, mask);
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return turned(state, rotation::rotate);
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return turned(state, mirror::mirror);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(SIDES, WATERLOGGED, CableColour.PROPERTY);
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moved) {
        if (old.is(this) && CableColour.of(old) == CableColour.of(state)
                && old.getValue(SIDES).equals(state.getValue(SIDES))) {
            return;
        }
        registered(level, pos, this);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moved) {
        if (!replacement.is(this) && level instanceof ServerLevel server) {
            var service = NetworkService.current();
            if (service != null) service.blockRemoved(server, pos);
        }
        super.onRemove(state, level, pos, replacement, moved);
    }
}
