package dev.trunkline.mod.mixin;

import dev.trunkline.mod.device.CableGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Nor does a bucket, held or in a dispenser. */
@Mixin(BucketItem.class)
public abstract class CableBucketMixin {
    @Inject(method = "emptyContents(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/level/Level;"
            + "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/BlockHitResult;)Z", at = @At("HEAD"),
            cancellable = true)
    private void trunkline$protectedCable(Player player, Level level, BlockPos pos, BlockHitResult hit,
            CallbackInfoReturnable<Boolean> result) {
        if (CableGuard.stopsBucket(player, level, pos)) result.setReturnValue(false);
    }

    /** NeoForge places through this one, which only it has. */
    @Inject(method = "emptyContents(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/level/Level;"
            + "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/BlockHitResult;"
            + "Lnet/minecraft/world/item/ItemStack;)Z", at = @At("HEAD"), cancellable = true, remap = false,
            require = 0)
    private void trunkline$protectedCableNeoForge(Player player, Level level, BlockPos pos, BlockHitResult hit,
            ItemStack container, CallbackInfoReturnable<Boolean> result) {
        if (CableGuard.stopsBucket(player, level, pos)) result.setReturnValue(false);
    }
}
