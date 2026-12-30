package dev.trunkline.neoforge.shots;

import de.maxhenkel.voicechat.api.ForgeVoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import dev.trunkline.shots.VoiceProbe;

/**
 * How the voice mod finds the harness's probe on NeoForge; Fabric names it in its metadata. Nothing else refers
 * to this class, so without the voice mod it is never loaded.
 */
@ForgeVoicechatPlugin
public final class ShotsVoicePlugin implements VoicechatPlugin {
    private final VoiceProbe probe = new VoiceProbe();

    @Override
    public String getPluginId() {
        return probe.getPluginId();
    }

    @Override
    public void initialize(VoicechatApi api) {
        probe.initialize(api);
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        probe.registerEvents(registration);
    }
}
