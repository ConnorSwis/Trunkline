package dev.trunkline.example;

import dev.trunkline.api.NetworkNodeBlock;
import dev.trunkline.api.ServiceHost;
import dev.trunkline.api.TrunklineApi;
import dev.trunkline.api.TrunklineException;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * A whole mod made with Trunkline's public Java API, and nothing but it: one block which answers every datagram
 * sent to its port 7 with the same bytes.
 *
 * <p>Place it against a network cable on a routed network and use it: it starts its service and says which
 * address it has. A computer can then talk to it with {@code trunkline.datagramOpen}.
 *
 * <p>This class is the same for every loader. Only registering the block and its item differs:
 * {@code ExampleFabric} and {@code ExampleNeoForge} under {@code fabric/src/example} and
 * {@code neoforge/src/example} do that and nothing else.
 *
 * <p>The three things a mod needs are shown in order: a block which is part of the network
 * ({@link NetworkNodeBlock}), the host running on it ({@link ServiceHost}) and its sockets and events.
 */
public final class EchoMod {
    public static final int PORT = 7;
    /** The id of the block and of its item. */
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("trunkline_example", "echo");

    /** 1. A block which cables connect to. SERVICE gives it one address, like a computer. */
    public static final class EchoBlock extends NetworkNodeBlock {
        EchoBlock(BlockBehaviour.Properties properties) {
            super(Role.SERVICE, properties);
        }

        @Override
        protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
                BlockHitResult hit) {
            if (level instanceof ServerLevel server) {
                try {
                    var address = start(server, pos).address().orElse("no address yet");
                    player.sendSystemMessage(Component.literal("Echo on port " + PORT + ": " + address));
                } catch (TrunklineException e) {
                    // Every failure has a stable code, such as "in_use" or "unreachable".
                    player.sendSystemMessage(Component.literal("Echo: " + e.getMessage()));
                }
            }
            return InteractionResult.sidedSuccess(level.isClientSide);
        }
    }

    public static final EchoBlock BLOCK = new EchoBlock(BlockBehaviour.Properties.of().strength(1));

    /**
     * 2. Starts the service of one block, on the server thread. Sockets do not survive a server restart, so call
     * it again after one; calling it while the service runs does nothing.
     */
    public static ServiceHost start(ServerLevel level, BlockPos pos) {
        ServiceHost host = TrunklineApi.get(level.getServer()).serviceHost(level, pos);
        int socket;
        try {
            socket = host.openDatagram(PORT);
        } catch (TrunklineException e) {
            if (e.code().equals("in_use")) return host; // already running
            throw e;
        }
        // 3. Events arrive as they would at a computer. The listener may run on any thread: use only the host.
        host.onEvent((name, arguments) -> {
            if (!name.equals("trunkline_datagram")) return;
            for (var next = host.receiveDatagram(socket); next.isPresent(); next = host.receiveDatagram(socket)) {
                var datagram = next.get();
                host.sendDatagram(socket, datagram.address(), datagram.port(), datagram.data());
            }
        });
        return host;
    }

    /** The item which places the block; a loader calls this once, when items are registered. */
    public static Item item() {
        return new BlockItem(BLOCK, new Item.Properties());
    }
}
