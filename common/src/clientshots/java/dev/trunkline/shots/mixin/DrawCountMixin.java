package dev.trunkline.shots.mixin;

import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.MeshData;
import dev.trunkline.shots.DrawCount;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Counts what {@link DrawCount} reports. */
@Mixin(BufferUploader.class)
public abstract class DrawCountMixin {
    @Inject(method = "drawWithShader", at = @At("HEAD"))
    private static void trunkline$count(MeshData mesh, CallbackInfo info) {
        DrawCount.drawn();
    }
}
