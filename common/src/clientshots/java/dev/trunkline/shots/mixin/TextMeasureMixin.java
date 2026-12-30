package dev.trunkline.shots.mixin;

import dev.trunkline.shots.DrawCount;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.FormattedText;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Counts the measuring and splitting of text for {@link DrawCount}. */
@Mixin(Font.class)
public abstract class TextMeasureMixin {
    @Inject(method = { "width(Ljava/lang/String;)I", "width(Lnet/minecraft/network/chat/FormattedText;)I" },
            at = @At("HEAD"))
    private void trunkline$width(CallbackInfoReturnable<Integer> info) {
        DrawCount.measured();
    }

    @Inject(method = "split(Lnet/minecraft/network/chat/FormattedText;I)Ljava/util/List;", at = @At("HEAD"))
    private void trunkline$split(FormattedText text, int width, CallbackInfoReturnable<?> info) {
        DrawCount.measured();
    }
}
