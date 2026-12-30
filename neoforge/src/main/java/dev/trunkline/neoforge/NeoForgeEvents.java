package dev.trunkline.neoforge;

import dev.trunkline.mod.Lifecycle;
import dev.trunkline.mod.device.DeviceHooks;
import dev.trunkline.mod.device.Wrenches;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Calls Lifecycle from the game bus's events. A client fires the level, chunk and death events for its own
 * copies of them too, in the same process as an integrated server: only the server's objects pass.
 */
final class NeoForgeEvents {
    private NeoForgeEvents() {
    }

    static void register(IEventBus gameBus) {
        gameBus.addListener((ServerStartedEvent event) -> Lifecycle.serverStarted(event.getServer()));
        gameBus.addListener((LevelEvent.Load event) -> {
            if (event.getLevel() instanceof ServerLevel level && level.dimension() == Level.OVERWORLD) {
                Lifecycle.overworldLoaded(level.getServer(), level);
            }
        });
        gameBus.addListener((ChunkEvent.Load event) -> {
            if (event.getLevel() instanceof ServerLevel level) {
                Lifecycle.chunkLoaded(level, event.getChunk().getPos());
            }
        });
        gameBus.addListener((ServerTickEvent.Post event) -> Lifecycle.serverTick(event.getServer()));
        gameBus.addListener((PlayerEvent.PlayerLoggedOutEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) Lifecycle.playerLeft(player);
        });
        // Fired before the death and cancellable: hear it last, when nobody can still prevent it.
        gameBus.addListener(EventPriority.LOWEST, (LivingDeathEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) Lifecycle.playerDied(player);
        });
        gameBus.addListener((PlayerEvent.PlayerChangedDimensionEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) Lifecycle.playerChangedWorld(player);
        });
        // Both sides: a click which is taken here must not be predicted as the block's or the item's own.
        // Low priority, so that a claim or protection mod which cancels the click is heard first.
        gameBus.addListener(EventPriority.LOW, (PlayerInteractEvent.RightClickBlock event) -> {
            // Refused without cancelling: the block may not be used.
            if (event.getUseBlock().isFalse()) return;
            var result = Wrenches.use(event.getEntity(), event.getLevel(), event.getHand(), event.getHitVec());
            if (result != InteractionResult.PASS) {
                event.setCanceled(true);
                event.setCancellationResult(result);
            }
        });
        gameBus.addListener((BlockEvent.BreakEvent event) -> {
            if (event.getLevel() instanceof ServerLevel level
                    && !DeviceHooks.mayBreak(event.getPlayer(), level, event.getPos())) {
                event.setCanceled(true);
            }
        });
        gameBus.addListener((ServerStoppedEvent event) -> Lifecycle.serverStopped(event.getServer()));
        gameBus.addListener((RegisterCommandsEvent event) -> Lifecycle.commands(event.getDispatcher()));
    }
}
