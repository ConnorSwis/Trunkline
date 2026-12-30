package dev.trunkline.mod.mixin;

import dev.trunkline.mod.device.CableGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * No mining progress on a protected cable or on what holds one, for any block: a patch cable lies on blocks of the
 * game and of other mods.
 */
@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class CableMiningMixin {
    @Inject(method = "getDestroyProgress", at = @At("HEAD"), cancellable = true)
    private void trunkline$protectedCable(Player player, BlockGetter level, BlockPos pos,
            CallbackInfoReturnable<Float> result) {
        if (CableGuard.refusesProgress(player, level, pos)) result.setReturnValue(0.0F);
    }
}
