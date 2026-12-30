package dev.trunkline.shots.mixin;

import dev.trunkline.shots.DrawCount;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Marks the start and end of a screen's drawing for {@link DrawCount}. */
@Mixin(Screen.class)
public abstract class ScreenDrawsMixin {
    @Inject(method = "renderWithTooltip", at = @At("HEAD"))
    private void trunkline$starts(GuiGraphics graphics, int mouseX, int mouseY, float delta, CallbackInfo info) {
        DrawCount.frameStarts();
    }

    @Inject(method = "renderWithTooltip", at = @At("RETURN"))
    private void trunkline$ends(GuiGraphics graphics, int mouseX, int mouseY, float delta, CallbackInfo info) {
        DrawCount.frameEnds();
    }
}
