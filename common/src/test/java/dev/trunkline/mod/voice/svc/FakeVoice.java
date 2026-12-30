package dev.trunkline.mod.voice.svc;

import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.Position;
import de.maxhenkel.voicechat.api.ServerLevel;
import de.maxhenkel.voicechat.api.ServerPlayer;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.LocationalAudioChannel;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.packets.MicrophonePacket;
import de.maxhenkel.voicechat.api.packets.StaticSoundPacket;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** Stand-ins for the voice mod's API interfaces that record what the relay does with them. */
final class FakeVoice {
    record Sent(UUID listener, UUID channel, String category, UUID sender, byte[] data) {
    }

    static final class Connection {
        boolean connected = true;
        boolean disabled;
        Group group;
    }

    static final class Speaker {
        final UUID id;
        final double[] position;
        final List<byte[]> audio = new ArrayList<>();
        int flushes;
        String category;
        float distance;
        Predicate<ServerPlayer> filter;

        Speaker(UUID id, double[] position) {
            this.id = id;
            this.position = position;
        }
    }

    private interface Handler {
        Object call(Object self, String method, Object[] args);
    }

    final Map<UUID, Connection> connections = new HashMap<>();
    final List<Sent> sent = new ArrayList<>();
    final List<Speaker> speakers = new ArrayList<>();
    int cancelled;
    final VoicechatServerApi api = fake(VoicechatServerApi.class, (self, method, args) -> switch (method) {
        case "getConnectionOf" -> connections.containsKey((UUID) args[0]) ? connection((UUID) args[0]) : null;
        case "getVoiceChatDistance" -> 48.0;
        case "fromServerLevel" -> fake(ServerLevel.class, (s, m, a) -> null);
        case "createPosition" -> position((double) args[0], (double) args[1], (double) args[2]);
        case "createLocationalAudioChannel" -> channel((UUID) args[0], (Position) args[2]);
        case "sendStaticSoundPacketTo" -> {
            var packet = (StaticSoundPacket) args[1];
            sent.add(new Sent(((VoicechatConnection) args[0]).getPlayer().getUuid(), packet.getChannelId(),
                    packet.getCategory(), packet.getSender(), packet.getOpusEncodedData()));
            yield null;
        }
        default -> throw new UnsupportedOperationException(method);
    });

    @SuppressWarnings("unchecked")
    private static <T> T fake(Class<T> type, Handler handler) {
        return (T) Proxy.newProxyInstance(FakeVoice.class.getClassLoader(), new Class<?>[] { type },
                (self, method, args) -> switch (method.getName()) {
                    case "equals" -> self == args[0];
                    case "hashCode" -> System.identityHashCode(self);
                    case "toString" -> "fake " + type.getSimpleName();
                    default -> handler.call(self, method.getName(), args);
                });
    }

    static ServerPlayer player(UUID id) {
        return fake(ServerPlayer.class, (self, method, args) -> method.equals("getUuid") ? id : null);
    }

    static Group group(UUID id, Group.Type type) {
        return fake(Group.class, (self, method, args) -> switch (method) {
            case "getId" -> id;
            case "getType" -> type;
            default -> throw new UnsupportedOperationException(method);
        });
    }

    private VoicechatConnection connection(UUID id) {
        var state = connections.get(id);
        return fake(VoicechatConnection.class, (self, method, args) -> switch (method) {
            case "getPlayer" -> player(id);
            case "isConnected" -> state.connected;
            case "isDisabled" -> state.disabled;
            case "getGroup" -> state.group;
            default -> throw new UnsupportedOperationException(method);
        });
    }

    private static Position position(double x, double y, double z) {
        return fake(Position.class, (self, method, args) -> switch (method) {
            case "getX" -> x;
            case "getY" -> y;
            case "getZ" -> z;
            default -> throw new UnsupportedOperationException(method);
        });
    }

    private LocationalAudioChannel channel(UUID id, Position at) {
        var speaker = new Speaker(id, new double[] { at.getX(), at.getY(), at.getZ() });
        speakers.add(speaker);
        return fake(LocationalAudioChannel.class, (self, method, args) -> {
            switch (method) {
                case "send" -> speaker.audio.add((byte[]) args[0]);
                case "flush" -> speaker.flushes++;
                case "setCategory" -> speaker.category = (String) args[0];
                case "setDistance" -> speaker.distance = (float) args[0];
                case "setFilter" -> {
                    @SuppressWarnings("unchecked")
                    var filter = (Predicate<ServerPlayer>) args[0];
                    speaker.filter = filter;
                }
                default -> throw new UnsupportedOperationException(method);
            }
            return null;
        });
    }

    private static StaticSoundPacket packet(UUID channel, String category, UUID sender, byte[] data) {
        return fake(StaticSoundPacket.class, (self, method, args) -> switch (method) {
            case "getChannelId" -> channel;
            case "getCategory" -> category;
            case "getSender" -> sender;
            case "getOpusEncodedData" -> data;
            default -> throw new UnsupportedOperationException(method);
        });
    }

    /** One microphone packet event from {@code speaker}, as the voice mod would raise it. */
    MicrophonePacketEvent event(UUID speaker, byte[] data, boolean whispering) {
        var values = new HashMap<String, Object>();
        var builder = fake(StaticSoundPacket.Builder.class, (self, method, args) -> {
            if (method.equals("build")) {
                return packet((UUID) values.get("channelId"), (String) values.get("category"), speaker, data);
            }
            values.put(method, args[0]);
            return self;
        });
        var microphone = fake(MicrophonePacket.class, (self, method, args) -> switch (method) {
            case "getOpusEncodedData" -> data;
            case "isWhispering" -> whispering;
            case "staticSoundPacketBuilder" -> builder;
            default -> throw new UnsupportedOperationException(method);
        });
        return fake(MicrophonePacketEvent.class, (self, method, args) -> switch (method) {
            case "getSenderConnection" -> connections.containsKey(speaker) ? connection(speaker) : null;
            case "getPacket" -> microphone;
            case "cancel" -> {
                cancelled++;
                yield true;
            }
            default -> throw new UnsupportedOperationException(method);
        });
    }
}
