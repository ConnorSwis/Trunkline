package dev.trunkline.mod.mixin;

import dev.trunkline.mod.device.CableGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Flowing water and lava do not wash a protected cable away. */
@Mixin(FlowingFluid.class)
public abstract class CableFluidMixin {
    @Inject(method = "canHoldFluid", at = @At("HEAD"), cancellable = true)
    private void trunkline$protectedCable(BlockGetter level, BlockPos pos, BlockState state, Fluid fluid,
            CallbackInfoReturnable<Boolean> result) {
        if (CableGuard.keepsFromFluid(level, pos, state)) result.setReturnValue(false);
    }
}
