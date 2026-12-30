package dev.trunkline.neoforge;

import de.maxhenkel.voicechat.api.ForgeVoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import dev.trunkline.mod.voice.svc.VoicePlugin;

/**
 * How the voice mod finds the shared plugin on NeoForge: by this annotation. Nothing else refers to this class,
 * so without the voice mod it is never loaded.
 */
@ForgeVoicechatPlugin
public final class NeoForgeVoicePlugin implements VoicechatPlugin {
    private final VoicePlugin shared = new VoicePlugin();

    @Override
    public String getPluginId() {
        return shared.getPluginId();
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        shared.registerEvents(registration);
    }
}
