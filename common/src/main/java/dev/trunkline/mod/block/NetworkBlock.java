package dev.trunkline.mod.block;

import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/** A block that is, or may be, part of the network graph. New kinds of block only need to implement this. */
public interface NetworkBlock {
    /** The graph node for this block, or null if it is not part of the graph. */
    NodeSpec nodeSpec(NodePos pos, UUID owner);

    /**
     * Where the body of the block is, in pixels (0 to 16) within its own space: cables draw their leads to it.
     * A block which does not fill its space says so here.
     */
    default AABB body(BlockState state) {
        return new AABB(0, 0, 0, 16, 16, 16);
    }

    /** The body as a cable arriving on {@code face} of the block sees it, for a block whose sides differ. */
    default AABB body(BlockState state, Direction face) {
        return body(state);
    }

    /** Puts into {@code attributes} what the block's state itself says about the device, over anything stored. */
    default void fromState(BlockState state, Map<String, String> attributes) {
    }

    /** As {@link #fromState}, for what only the blocks around can tell. */
    default void fromWorld(BlockGetter level, BlockPos pos, BlockState state, Map<String, String> attributes) {
    }

    /** Whether a cable arriving on {@code face} of the block has anything to connect to. */
    default boolean takesCable(BlockState state, Direction face) {
        return true;
    }

    /** The {@code mask} of a machine's node without the faces which take no cable. */
    default int faces(BlockState state, int mask) {
        for (var face : Direction.values()) {
            if (!takesCable(state, face)) mask &= ~(1 << face.ordinal());
        }
        return mask;
    }

    /** Whether a stored node still describes this block. */
    default boolean matches(NodeSpec stored) {
        var expected = nodeSpec(stored.pos(), null);
        return expected != null && expected.kind() == stored.kind() && expected.medium() == stored.medium();
    }
}
