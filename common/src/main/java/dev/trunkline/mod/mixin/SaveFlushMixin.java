package dev.trunkline.mod.mixin;

import dev.trunkline.mod.Faults;
import dev.trunkline.mod.device.DeviceVault;
import dev.trunkline.mod.persist.WorldStore;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * {@code /save-all flush} promises that the world is on disk when it returns; this makes it wait for the files
 * {@link WorldStore} writes on its own thread. Neither loader has an event for it. Every save of the world also
 * tells the device vault that placed devices are now in their chunks.
 */
@Mixin(MinecraftServer.class)
public abstract class SaveFlushMixin {
    @Inject(method = "saveAllChunks", at = @At("RETURN"))
    private void trunkline$flushStore(boolean suppressLog, boolean flush, boolean forced,
            CallbackInfoReturnable<Boolean> result) {
        var server = (MinecraftServer) (Object) this;
        // Nothing here may stop a save: the one at shutdown closes the levels after it.
        Faults.run("device vault", () -> DeviceVault.get(server).worldSaved());
        if (flush) WorldStore.flushAll(server);
    }
}
