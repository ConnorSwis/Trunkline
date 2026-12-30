package dev.trunkline.mod.block;

import com.mojang.serialization.MapCodec;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/** A thin cable. It is drawn connected to cables of the same medium and to network devices. */
public final class CableBlock extends PipeBlock implements NetworkBlock {
    private final Medium medium;
    private final MapCodec<CableBlock> codec;

    public CableBlock(Medium medium, Properties properties) {
        super(0.1875F, properties);
        this.medium = medium;
        this.codec = simpleCodec(p -> new CableBlock(medium, p));
        var state = stateDefinition.any();
        for (var property : PROPERTY_BY_DIRECTION.values()) state = state.setValue(property, false);
        registerDefaultState(state.setValue(CableColour.PROPERTY, CableColour.NONE));
    }

    @Override
    protected MapCodec<CableBlock> codec() {
        return codec;
    }

    @Override
    public NodeSpec nodeSpec(NodePos pos, UUID owner) {
        return NodeSpec.cable(pos, medium);
    }

    public Medium medium() {
        return medium;
    }

    @Override
    public void fromState(BlockState state, Map<String, String> attributes) {
        CableColour.describe(state, attributes);
    }

    /** Whether the cable {@code self} and the block beside it are linked, and so are drawn joined. */
    static boolean connects(BlockState self, BlockState neighbour, Direction toward) {
        if (neighbour.getBlock() instanceof NetworkBlock network
                && !network.takesCable(neighbour, toward.getOpposite())) {
            return false;
        }
        return connects(self, neighbour);
    }

    /** The same without regard to the side. */
    static boolean connects(BlockState self, BlockState neighbour) {
        var medium = self.getBlock() instanceof CableBlock cable ? cable.medium : Medium.COPPER;
        var block = neighbour.getBlock();
        if (block instanceof CableBlock || block instanceof PatchCableBlock) {
            var other = block instanceof CableBlock cable ? cable.medium : Medium.COPPER;
            return other == medium && CableColour.of(self).joins(CableColour.of(neighbour));
        }
        if (block instanceof DeviceBlock device) return device.type().kind() != null;
        // Other network blocks, such as those of add-ons; masts carry no cable.
        return block instanceof NetworkBlock && !(block instanceof TowerMastBlock);
    }

    /** A cable put against a coloured one takes its colour. */
    static CableColour taken(BlockPlaceContext context) {
        return CableColour.of(context.getLevel()
                .getBlockState(context.getClickedPos().relative(context.getClickedFace().getOpposite())));
    }

    /** The state with its arms as the neighbours of that place want them. */
    public BlockState shaped(BlockState state, BlockGetter level, BlockPos pos) {
        return connected(state, level, pos);
    }

    private BlockState connected(BlockState state, BlockGetter level, BlockPos pos) {
        for (var direction : Direction.values()) {
            state = state.setValue(PROPERTY_BY_DIRECTION.get(direction), connects(state, level.getBlockState(pos.relative(direction)), direction));
        }
        return state;
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return connected(defaultBlockState().setValue(CableColour.PROPERTY, taken(context)), context.getLevel(),
                context.getClickedPos());
    }

    /** Whoever places a cable owns it. */
    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        var service = NetworkService.current();
        if (service != null && service.engine() != null && level instanceof ServerLevel server
                && placer instanceof Player player) {
            // NeoForge calls this before onPlace.
            service.blockPlaced(server, pos, this, null);
            service.engine().setCableOwner(Positions.node(level, pos), player.getUUID().toString());
        }
    }

    @Override
    protected BlockState updateShape(BlockState state, Direction direction, BlockState neighbour, LevelAccessor level,
            BlockPos pos, BlockPos neighbourPos) {
        return state.setValue(PROPERTY_BY_DIRECTION.get(direction), connects(state, neighbour, direction));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(NORTH, EAST, SOUTH, WEST, UP, DOWN, CableColour.PROPERTY);
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moved) {
        if (!(level instanceof ServerLevel server)) return;
        var service = NetworkService.current();
        // Dyeing keeps the block and changes what it links to.
        if (service != null && (!old.is(this) || CableColour.of(old) != CableColour.of(state))) {
            service.blockPlaced(server, pos, this, null);
        }
        // Cables put down by commands have no placement context, so look around now; also when a command
        // replaces a cable with one of another shape.
        var shaped = connected(state, level, pos);
        if (shaped != state) level.setBlock(pos, shaped, Block.UPDATE_CLIENTS);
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
