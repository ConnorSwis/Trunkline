package dev.trunkline.api;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.net.NetworkService;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Extend this to make a block of your own part of the network: cables connect to it, it survives being
 * unloaded, and it leaves the network when it is really removed. Register the block as usual. If you override
 * {@code onPlace} or {@code onRemove}, call {@code super}.
 */
public abstract class NetworkNodeBlock extends Block implements NetworkBlock {
    /** What the block is to the network. */
    public enum Role {
        /** An endpoint with one address, on which {@link TrunklineNetwork#serviceHost} runs a service. */
        SERVICE,
        /** Joins everything connected to it into one network, like a switch. */
        SWITCH
    }

    private final Role role;

    protected NetworkNodeBlock(Role role, Properties properties) {
        super(properties);
        this.role = role;
    }

    public final Role role() {
        return role;
    }

    /** Used by Trunkline. */
    @Override
    public final NodeSpec nodeSpec(NodePos pos, UUID owner) {
        return NodeSpec.device(pos, role == Role.SERVICE ? NodeKind.NIC : NodeKind.SWITCH,
                owner == null ? Map.of() : Map.of("owner", owner.toString()));
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState old, boolean moved) {
        super.onPlace(state, level, pos, old, moved);
        if (old.is(this) || !(level instanceof ServerLevel server)) return;
        var service = NetworkService.current();
        if (service != null) service.blockPlaced(server, pos, this, null);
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
