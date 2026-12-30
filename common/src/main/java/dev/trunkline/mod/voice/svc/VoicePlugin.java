package dev.trunkline.mod.voice.svc;

import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent;
import dev.trunkline.mod.voice.VoiceMod;

/**
 * The {@code voicechat} entrypoint: only the voice mod asks for it, so without that mod this class is never
 * loaded. Nothing outside this package may refer to the voice mod's classes.
 */
public final class VoicePlugin implements VoicechatPlugin {
    private static volatile SvcRelay relay;

    static SvcRelay relay() {
        return relay;
    }

    @Override
    public String getPluginId() {
        return "trunkline";
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(VoicechatServerStartedEvent.class, event -> start(event.getVoicechat()));
        registration.registerEvent(VoicechatServerStoppedEvent.class, event -> stop());
        // Late, so that a plugin that mutes a player by cancelling the event is obeyed.
        registration.registerEvent(MicrophonePacketEvent.class, VoicePlugin::microphone, -100);
    }

    private static void microphone(MicrophonePacketEvent event) {
        var current = relay;
        if (current != null) current.onMicrophone(event);
    }

    static void start(VoicechatServerApi api) {
        category(api, SvcRelay.CATEGORY, "Phone calls", "Call volume");
        category(api, SvcRelay.SPEAKER_CATEGORY, "Phone speakers", "Speakerphone volume");
        relay = new SvcRelay(api, VoiceMod::snapshot);
        VoiceMod.backend(relay);
    }

    private static void stop() {
        relay = null;
        VoiceMod.backend(null);
    }

    private static void category(VoicechatServerApi api, String id, String name, String description) {
        api.registerVolumeCategory(api.volumeCategoryBuilder()
                .setId(id)
                .setName(name)
                .setNameTranslationKey("category.trunkline." + id)
                .setDescription(description)
                .setDescriptionTranslationKey("category.trunkline." + id + ".description")
                .build());
    }
}
