package dev.trunkline.mod.mixin;

import dev.trunkline.mod.device.CableGuard;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * An explosion leaves protected cables and what holds them. All of its blocks are looked at before the first one
 * goes, so each network is walked once, and the clients are not told of those which stay.
 */
@Mixin(Explosion.class)
public abstract class CableExplosionMixin {
    @Shadow
    @Final
    private Level level;

    @Shadow
    @Final
    private ObjectArrayList<BlockPos> toBlow;

    @Inject(method = "finalizeExplosion", at = @At("HEAD"))
    private void trunkline$protectedCables(boolean particles, CallbackInfo info) {
        if (!level.isClientSide) toBlow.removeIf(pos -> CableGuard.keeps(level, pos));
    }
}
