package dev.trunkline.fabric;

import dev.trunkline.mod.Lifecycle;
import dev.trunkline.mod.device.DeviceHooks;
import dev.trunkline.mod.device.Wrenches;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

/** Calls Lifecycle from Fabric's server events. */
final class FabricEvents {
    private FabricEvents() {
    }

    static void register() {
        ServerLifecycleEvents.SERVER_STARTED.register(Lifecycle::serverStarted);
        ServerWorldEvents.LOAD.register((server, level) -> {
            if (level.dimension() == Level.OVERWORLD) Lifecycle.overworldLoaded(server, level);
        });
        ServerChunkEvents.CHUNK_LOAD.register((level, chunk) -> Lifecycle.chunkLoaded(level, chunk.getPos()));
        ServerTickEvents.END_SERVER_TICK.register(Lifecycle::serverTick);
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> Lifecycle.playerLeft(handler.getPlayer()));
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer player) Lifecycle.playerDied(player);
        });
        ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register(
                (player, from, to) -> Lifecycle.playerChangedWorld(player));
        ServerLifecycleEvents.SERVER_STOPPED.register(Lifecycle::serverStopped);
        // Both sides: a click which is taken here must not be predicted as the block's or the item's own.
        // After the default listeners, so that a claim or protection mod which refuses the click is asked first.
        var wrench = ResourceLocation.fromNamespaceAndPath("trunkline", "wrench");
        UseBlockCallback.EVENT.addPhaseOrdering(Event.DEFAULT_PHASE, wrench);
        UseBlockCallback.EVENT.register(wrench, Wrenches::use);
        PlayerBlockBreakEvents.BEFORE.register(
                (level, player, pos, state, entity) -> DeviceHooks.mayBreak(player, level, pos));
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, access, environment) -> Lifecycle.commands(dispatcher));
    }
}
