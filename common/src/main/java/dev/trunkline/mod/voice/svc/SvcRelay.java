package dev.trunkline.mod.voice.svc;

import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.LocationalAudioChannel;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.voice.VoiceBackend;
import dev.trunkline.mod.voice.VoiceSnapshot;
import dev.trunkline.mod.voice.VoiceWorld;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Relays microphone packets along the routes of the current snapshot. It never cancels the event, so proximity
 * chat and groups work as they do without us, and it stores no audio.
 */
final class SvcRelay implements VoiceBackend {
    static final String CATEGORY = "phone";
    static final String SPEAKER_CATEGORY = "phone_speaker";
    /** How far a phone block's speaker carries; more than {@code VoiceBridge.HANDSET_RANGE}. */
    static final float SPEAKER_DISTANCE = 12;

    private final VoicechatServerApi api;
    private final Supplier<VoiceSnapshot> snapshot;

    SvcRelay(VoicechatServerApi api, Supplier<VoiceSnapshot> snapshot) {
        this.api = api;
        this.snapshot = snapshot;
    }

    VoicechatServerApi api() {
        return api;
    }

    private static boolean usable(VoicechatConnection connection) {
        return connection != null && connection.isConnected() && !connection.isDisabled();
    }

    @Override
    public boolean connected(UUID player) {
        return usable(api.getConnectionOf(player));
    }

    /** Runs on the voice mod's packet thread. */
    void onMicrophone(MicrophonePacketEvent event) {
        var sender = event.getSenderConnection();
        if (!usable(sender)) return;
        var speaker = sender.getPlayer().getUuid();
        var current = snapshot.get();
        var routes = current.from(speaker);
        if (routes.isEmpty()) return;
        var packet = event.getPacket();
        var data = packet.getOpusEncodedData();
        boolean end = data.length == 0;
        double range = api.getVoiceChatDistance();
        // Whispers carry half as far in the voice mod's default settings; the API does not tell.
        if (packet.isWhispering()) range /= 2;
        for (var route : routes) {
            if (route.silent() && !end) continue;
            var listener = api.getConnectionOf(route.listener());
            if (!usable(listener)) continue;
            if (route.speakerphone() != null) {
                var channel = (LocationalAudioChannel) route.speakerphone();
                if (end) channel.flush();
                else channel.send(data);
            } else if (end || !heardDirectly(current, sender, listener, route.listener(), range)) {
                api.sendStaticSoundPacketTo(listener, packet.staticSoundPacketBuilder()
                        .channelId(route.channel()).category(CATEGORY).build());
            }
        }
    }

    /** Whether the voice mod itself already plays the speaker to this listener, by group or proximity. */
    private static boolean heardDirectly(VoiceSnapshot snapshot, VoicechatConnection speaker,
            VoicechatConnection listener, UUID listenerId, double range) {
        var group = speaker.getGroup();
        var other = listener == null ? null : listener.getGroup();
        if (group != null && other != null && group.getId().equals(other.getId())) return true;
        if (group != null && group.getType() != Group.Type.OPEN) return false;
        if (other != null && other.getType() == Group.Type.ISOLATED) return false;
        return snapshot.near(speaker.getPlayer().getUuid(), listenerId, range);
    }

    private static boolean within(VoiceWorld.Where where, NodePos block, double distance) {
        double x = where.x() - (block.x() + 0.5), y = where.y() - (block.y() + 0.5), z = where.z() - (block.z() + 0.5);
        return where.dim().equals(block.dim()) && x * x + y * y + z * z <= distance * distance;
    }

    @Override
    public Object openSpeaker(Object level, NodePos block, UUID remote) {
        var channel = api.createLocationalAudioChannel(UUID.randomUUID(), api.fromServerLevel(level),
                api.createPosition(block.x() + 0.5, block.y() + 0.5, block.z() + 0.5));
        if (channel == null) return null;
        channel.setCategory(SPEAKER_CATEGORY);
        channel.setDistance(SPEAKER_DISTANCE);
        channel.setFilter(player -> {
            var id = player.getUuid();
            if (id.equals(remote)) return false;
            var current = snapshot.get();
            // The voice mod sends a placed source as far as normal speech; nobody out of earshot gets a copy.
            var where = current.players().get(id);
            var speaker = api.getConnectionOf(remote);
            return speaker != null && where != null && within(where, block, SPEAKER_DISTANCE)
                    && !heardDirectly(current, speaker, api.getConnectionOf(id), id, api.getVoiceChatDistance());
        });
        return channel;
    }
}
