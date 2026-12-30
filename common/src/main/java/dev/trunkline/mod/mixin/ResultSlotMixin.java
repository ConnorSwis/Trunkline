package dev.trunkline.mod.mixin;

import dev.trunkline.mod.device.ClearDeviceRecipe;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A recipe is not told who crafts. Clearing a device needs to know: by its owner the record is erased, by anybody
 * else it is kept (internet contract section 14). Neither loader has an event before the ingredients go.
 */
@Mixin(ResultSlot.class)
public abstract class ResultSlotMixin {
    @Inject(method = "onTake", at = @At("HEAD"))
    private void trunkline$crafting(Player player, ItemStack stack, CallbackInfo info) {
        ClearDeviceRecipe.crafting(player.getUUID());
    }

    @Inject(method = "onTake", at = @At("RETURN"))
    private void trunkline$crafted(Player player, ItemStack stack, CallbackInfo info) {
        ClearDeviceRecipe.crafting(null);
    }
}
