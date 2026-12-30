package dev.trunkline.shots;

import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.ClientReceiveSoundEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import java.util.Map;
import java.util.TreeMap;

/**
 * Sends a generated tone as if it were microphone audio (no device is opened) and counts the audio the voice
 * server sends back. Uses Simple Voice Chat internals by reflection, so it only exists in the harness.
 */
public final class VoiceProbe implements VoicechatPlugin {
    private static volatile VoicechatApi api;
    private static final Map<String, Integer> RECEIVED = new TreeMap<>();
    private static long sequence;

    @Override
    public String getPluginId() {
        return "trunkline_probe";
    }

    @Override
    public void initialize(VoicechatApi voicechat) {
        api = voicechat;
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(ClientReceiveSoundEvent.EntitySound.class, e -> count("entity", e));
        registration.registerEvent(ClientReceiveSoundEvent.LocationalSound.class, e -> count("locational", e));
        registration.registerEvent(ClientReceiveSoundEvent.StaticSound.class, e -> count("static", e));
    }

    private static synchronized void count(String kind, ClientReceiveSoundEvent event) {
        boolean loud = false;
        for (short sample : event.getRawAudio()) loud |= Math.abs(sample) > 500;
        RECEIVED.merge(kind + " channel=" + event.getId() + (loud ? " audible" : " silent"), 1, Integer::sum);
    }

    static synchronized String received() {
        return RECEIVED.isEmpty() ? "nothing" : RECEIVED.toString();
    }

    static synchronized void reset() {
        RECEIVED.clear();
    }

    private static Object client() throws ReflectiveOperationException {
        return Class.forName("de.maxhenkel.voicechat.voice.client.ClientManager").getMethod("getClient").invoke(null);
    }

    static String status() {
        try {
            var client = client();
            if (client == null) return "voice mod present, no client session";
            var connection = client.getClass().getMethod("getConnection").invoke(client);
            var mic = client.getClass().getMethod("getMicThread").invoke(client);
            if (connection == null) return "no connection, micThread=" + mic;
            return "initialized=" + connection.getClass().getMethod("isInitialized").invoke(connection)
                    + " connected=" + connection.getClass().getMethod("isConnected").invoke(connection)
                    + " micThread=" + mic;
        } catch (ClassNotFoundException e) {
            return "voice mod absent";
        } catch (ReflectiveOperationException e) {
            return "probe failed: " + e;
        }
    }

    /** Sends {@code frames} 20 ms frames of a 440 Hz tone on a background thread. */
    static void send(int frames) {
        var thread = new Thread(() -> {
            try {
                var client = client();
                var connection = client.getClass().getMethod("getConnection").invoke(client);
                var packetType = Class.forName("de.maxhenkel.voicechat.voice.common.Packet");
                var mic = Class.forName("de.maxhenkel.voicechat.voice.common.MicPacket")
                        .getConstructor(byte[].class, boolean.class, long.class);
                var message = Class.forName("de.maxhenkel.voicechat.voice.common.NetworkMessage")
                        .getConstructor(packetType);
                var send = connection.getClass().getMethod("sendToServer", message.getDeclaringClass());
                var encoder = api.createEncoder();
                int sent = 0;
                for (int f = 0; f < frames; f++) {
                    var audio = new short[960];
                    for (int i = 0; i < audio.length; i++) {
                        audio[i] = (short) (8000 * Math.sin(2 * Math.PI * 440 * (f * 960 + i) / 48000.0));
                    }
                    var data = encoder.encode(audio);
                    if ((boolean) send.invoke(connection, message.newInstance(mic.newInstance(data, false, sequence++)))) {
                        sent++;
                    }
                    Thread.sleep(20);
                }
                send.invoke(connection, message.newInstance(mic.newInstance(new byte[0], false, sequence++)));
                encoder.close();
                org.slf4j.LoggerFactory.getLogger("trunkline-drive").info("Sent {} of {} synthetic frames", sent, frames);
            } catch (Exception e) {
                org.slf4j.LoggerFactory.getLogger("trunkline-drive").error("Voice probe failed", e);
            }
        }, "trunkline-voice-probe");
        thread.setDaemon(true);
        thread.start();
    }
}
