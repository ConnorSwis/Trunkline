package dev.trunkline.shots.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The harness never opens a microphone: Simple Voice Chat's capture thread is not started. */
@Pseudo
@Mixin(targets = "de.maxhenkel.voicechat.voice.client.ClientVoicechat", remap = false)
public class NoMicrophoneMixin {
    @Inject(method = "startMicThread", at = @At("HEAD"), cancellable = true, remap = false)
    private void trunkline$noMicrophone(CallbackInfo info) {
        org.slf4j.LoggerFactory.getLogger("trunkline-drive").info("Microphone thread suppressed by the harness");
        info.cancel();
    }
}
