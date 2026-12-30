package dev.trunkline.mod.mixin;

import dev.trunkline.mod.device.CableGuard;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Nothing is newly joined to somebody else's protected cable by placing it. */
@Mixin(BlockItem.class)
public abstract class CablePlacingMixin {
    @Inject(method = "canPlace", at = @At("RETURN"), cancellable = true)
    private void trunkline$protectedCable(BlockPlaceContext context, BlockState state,
            CallbackInfoReturnable<Boolean> result) {
        var player = context.getPlayer();
        if (result.getReturnValueZ() && player != null
                && CableGuard.stopsJoin(player, context.getLevel(), context.getClickedPos(), state)) {
            result.setReturnValue(false);
        }
    }
}
