package dev.trunkline.shots.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps Simple Voice Chat from asking macOS for microphone access. */
@Pseudo
@Mixin(targets = "de.maxhenkel.voicechat.voice.client.ClientManager", remap = false)
public class NoPermissionPromptMixin {
    @Inject(method = "checkMicrophonePermissions", at = @At("HEAD"), cancellable = true, remap = false)
    private void trunkline$noPrompt(CallbackInfo info) {
        info.cancel();
    }
}
