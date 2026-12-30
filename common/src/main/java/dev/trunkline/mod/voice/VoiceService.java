package dev.trunkline.mod.voice;

import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.phone.ActiveCall;
import dev.trunkline.core.phone.CallInfo;
import dev.trunkline.core.phone.ConferenceLink;
import dev.trunkline.core.phone.PhoneObserver;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.core.phone.PhoneStatus;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * The voice layer of one server: remembers who picked up which telephone and for which of its calls, ends that
 * when the device is lost, and publishes a {@link VoiceSnapshot} every tick from what the core allows: two-party
 * calls and pairs of conference members, none of them held, waiting or still being announced.
 */
public final class VoiceService implements VoiceBridge {

    private static final class Binding {
        final int hostId;
        final UUID player;
        final NodePos block;
        /** The calls this player took up: no other call of the phone carries their voice, or plays to them. */
        final Set<String> calls = new HashSet<>();
        boolean speaker;

        Binding(int hostId, UUID player, NodePos block) {
            this.hostId = hostId;
            this.player = player;
            this.block = block;
        }
    }

    private record ChannelKey(String callId, int speakerHost, int listenerHost, UUID speaker) {
    }

    private record SpeakerKey(ChannelKey channel, NodePos block) {
    }

    private final NetEngine engine;
    private final VoiceWorld world;
    private final Supplier<VoiceBackend> backend;
    private final boolean voiceModPresent;
    private final Map<Integer, Binding> bindings = new HashMap<>();
    private final Map<ChannelKey, UUID> channels = new HashMap<>();
    private final Map<SpeakerKey, Object> speakers = new HashMap<>();
    private final AtomicReference<VoiceSnapshot> snapshot = new AtomicReference<>(VoiceSnapshot.EMPTY);
    private volatile Map<Integer, String> statuses = Map.of();
    private VoiceBackend speakerBackend;

    public VoiceService(NetEngine engine, VoiceWorld world, Supplier<VoiceBackend> backend, boolean voiceModPresent) {
        this.engine = engine;
        this.world = world;
        this.backend = backend;
        this.voiceModPresent = voiceModPresent;
        // Both are called from any thread, so neither may lock this object.
        engine.phones().observe(new PhoneObserver() {
            @Override
            public void changed(int hostId, NodePos phone, PhoneStatus status) {
                VoiceService.this.changed(hostId, status);
            }

            @Override
            public void callsChanged(int hostId, NodePos phone, List<CallInfo> calls) {
                // A hold takes effect at once; the next tick restores what may still be heard.
                if (calls.stream().anyMatch(c -> c.held() || c.heldByPeer())) {
                    snapshot.updateAndGet(s -> s.without(hostId));
                }
            }
        });
        engine.phones().voiceStatus(this::status);
    }

    public VoiceSnapshot snapshot() {
        return snapshot.get();
    }

    private void changed(int hostId, PhoneStatus status) {
        if (status.state() != PhoneState.ACTIVE || !status.consented()) {
            snapshot.updateAndGet(s -> s.without(hostId));
        } else if (status.muted()) {
            snapshot.updateAndGet(s -> s.muted(hostId));
        }
    }

    private String status(int hostId) {
        if (!voiceModPresent) return "no_voice_mod";
        if (backend.get() == null) return "disconnected";
        return statuses.getOrDefault(hostId, "ready");
    }

    @Override
    public boolean hasVoice(UUID player) {
        var voice = backend.get();
        return voiceModPresent && voice != null && voice.connected(player);
    }

    private static boolean live(PhoneState state) {
        return state == PhoneState.DIALING || state == PhoneState.RINGING_OUT || state == PhoneState.RINGING_IN
                || state == PhoneState.ACTIVE;
    }

    @Override
    public synchronized boolean pickUp(int hostId, String callId, UUID player, NodePos phoneBlock) {
        var calls = engine.phones().calls(hostId);
        var call = calls.stream().filter(c -> c.callId().equals(callId)).findFirst().orElse(null);
        if (call == null || !live(call.state()) || !call.consented()) return false;
        if ((hostId < 0) != (phoneBlock != null)) return false;
        if (phoneBlock != null) {
            try {
                if (engine.phones().hostId(phoneBlock) != hostId) return false;
            } catch (NetException e) {
                return false;
            }
        }
        var binding = new Binding(hostId, player, phoneBlock);
        if (!holds(binding, world.players())) return false;
        // A person is on one phone at a time: picking up another one ends the previous.
        for (var other : List.copyOf(bindings.values())) {
            if (other.player.equals(player) && other.hostId != hostId && !other.calls.contains(callId)) end(other);
        }
        var previous = bindings.get(hostId);
        if (previous != null && previous.player.equals(player) && Objects.equals(previous.block, phoneBlock)) {
            previous.calls.add(callId);
            return true;
        }
        if (previous != null) {
            snapshot.updateAndGet(s -> s.without(hostId));
            // The phone changed hands: what the last person agreed to does not pass on.
            if (!previous.player.equals(player)) {
                for (var other : calls) {
                    if (!other.callId().equals(callId)) engine.phones().revokeConsent(hostId, other.callId());
                }
            }
        }
        binding.calls.add(callId);
        bindings.put(hostId, binding);
        return true;
    }

    @Override
    public synchronized boolean setSpeaker(int hostId, UUID player, boolean on) {
        var binding = bindings.get(hostId);
        if (binding == null || !binding.player.equals(player)
                || binding.block == null && binding.hostId < dev.trunkline.core.phone.Phones.HANDHELD_HOSTS) {
            return false;
        }
        if (binding.speaker != on) {
            binding.speaker = on;
            // Takes effect on the next tick; meanwhile nothing goes the old way.
            snapshot.updateAndGet(s -> s.without(hostId));
        }
        return true;
    }

    @Override
    public synchronized boolean speaker(int hostId) {
        var binding = bindings.get(hostId);
        return binding != null && binding.speaker;
    }

    @Override
    public synchronized void release(int hostId) {
        if (bindings.remove(hostId) != null) snapshot.updateAndGet(s -> s.without(hostId));
    }

    /** The player died or left: every call they are on ends. */
    public synchronized void playerLost(UUID player) {
        for (var binding : List.copyOf(bindings.values())) {
            if (binding.player.equals(player)) end(binding);
        }
    }

    private boolean ongoing(Binding binding) {
        return engine.phones().calls(binding.hostId).stream().anyMatch(c -> binding.calls.contains(c.callId()));
    }

    /** The device is lost to this player: every call on it ends, a hosted conference with it. */
    private void end(Binding binding) {
        release(binding.hostId);
        if (ongoing(binding)) engine.phones().hangupAll(binding.hostId);
    }

    private boolean holds(Binding binding, Map<UUID, VoiceWorld.Where> players) {
        var where = players.get(binding.player);
        if (where == null || !where.present()) return false;
        var block = binding.block;
        if (block == null) return world.carriesPocket(binding.player, binding.hostId);
        if (!where.dim().equals(block.dim())) return false;
        double x = where.x() - (block.x() + 0.5), y = where.y() - (block.y() + 0.5), z = where.z() - (block.z() + 0.5);
        return x * x + y * y + z * z <= HANDSET_RANGE * HANDSET_RANGE;
    }

    /** Forgets finished calls and hangs up for players who no longer have the device. */
    public synchronized void checkDevices() {
        checkDevices(world.players());
    }

    private void checkDevices(Map<UUID, VoiceWorld.Where> players) {
        for (var binding : List.copyOf(bindings.values())) {
            var live = engine.phones().calls(binding.hostId).stream().filter(c -> live(c.state()))
                    .map(CallInfo::callId).collect(Collectors.toSet());
            binding.calls.retainAll(live);
            if (binding.calls.isEmpty()) release(binding.hostId);
            else if (!holds(binding, players)) end(binding);
        }
    }

    /** What one tick's routing collects. */
    private final class Routing {
        final VoiceBackend voice;
        final Map<UUID, VoiceWorld.Where> players;
        final Map<UUID, List<VoiceSnapshot.Route>> routes = new HashMap<>();
        final Set<ChannelKey> usedChannels = new HashSet<>();
        final Set<SpeakerKey> usedSpeakers = new HashSet<>();

        Routing(VoiceBackend voice, Map<UUID, VoiceWorld.Where> players) {
            this.voice = voice;
            this.players = players;
        }

        /** One direction. Nobody hears their own voice, and nobody hears anyone twice. */
        void add(String call, Binding from, Binding to, boolean silent) {
            if (from.player.equals(to.player) || routes.getOrDefault(from.player, List.of()).stream()
                    .anyMatch(r -> r.listener().equals(to.player))) {
                return;
            }
            var key = new ChannelKey(call, from.hostId, to.hostId, from.player);
            // A static channel that was not routed for a while gets a new id: the client would drop
            // packets numbered below the last one it saw there.
            UUID channel = null;
            Object speakerphone = null;
            if (to.speaker) {
                // A cellphone's speaker is wherever its holder stands.
                var at = to.block != null ? to.block : standing(players.get(to.player));
                var speakerKey = new SpeakerKey(key, at);
                speakerphone = speakers.get(speakerKey);
                if (speakerphone == null) {
                    speakerphone = openSpeaker(voice, at, from.player);
                    if (speakerphone != null) speakers.put(speakerKey, speakerphone);
                }
                usedSpeakers.add(speakerKey);
                if (speakerphone == null) return;
            } else {
                usedChannels.add(key);
                channel = channels.computeIfAbsent(key, k -> UUID.randomUUID());
            }
            routes.computeIfAbsent(from.player, p -> new ArrayList<>()).add(new VoiceSnapshot.Route(
                    from.hostId, to.hostId, to.player, channel, silent, speakerphone));
        }

        void direct(ActiveCall call) {
            if (!call.consented()) return;
            var first = binding(call, call.first());
            var second = binding(call, call.second());
            if (first == null || second == null) return;
            if (!voice.connected(first.player) || !voice.connected(second.player)) return;
            // The core notices a cut path only after seconds of silence; audio must stop now.
            boolean path = path(call);
            add(call.callId(), first, second, call.first().muted() || !path);
            add(call.callId(), second, first, call.second().muted() || !path);
        }

        /** Two members of one conference. The host must be there and have taken up both calls. */
        void conference(ConferenceLink link) {
            var host = bindings.get(link.hostId());
            if (host == null || !host.calls.contains(link.first().callId())
                    || !host.calls.contains(link.second().callId())) {
                return;
            }
            var one = member(link, link.first());
            var two = member(link, link.second());
            var first = binding(link.first(), one);
            var second = binding(link.second(), two);
            if (first == null || second == null) return;
            if (!voice.connected(first.player) || !voice.connected(second.player)) return;
            boolean path = path(link.first()) && path(link.second());
            var key = link.first().callId() + "+" + link.second().callId();
            add(key, first, second, one.muted() || !path);
            add(key, second, first, two.muted() || !path);
        }
    }

    private static ActiveCall.Party member(ConferenceLink link, ActiveCall call) {
        return call.first().hostId() == link.hostId() ? call.second() : call.first();
    }

    /** Once per server tick. */
    public synchronized void tick() {
        var players = Map.copyOf(world.players());
        checkDevices(players);
        var voice = backend.get();
        if (voice != speakerBackend) {
            speakers.clear();
            speakerBackend = voice;
        }
        var routing = new Routing(voice, players);
        var states = new HashMap<Integer, String>();
        if (voice != null) {
            for (var binding : bindings.values()) {
                states.put(binding.hostId, voice.connected(binding.player) ? "ready" : "disconnected");
            }
            // Listing calls compares every pair of phones, so only when somebody is on one.
            if (!bindings.isEmpty()) engine.phones().activeCalls().forEach(routing::direct);
            if (bindings.size() >= 3) engine.phones().conferenceLinks().forEach(routing::conference);
        }
        channels.keySet().retainAll(routing.usedChannels);
        speakers.keySet().retainAll(routing.usedSpeakers);
        routing.routes.replaceAll((speaker, list) -> List.copyOf(list));
        statuses = Map.copyOf(states);
        snapshot.set(new VoiceSnapshot(Map.copyOf(routing.routes), players));
    }

    private static NodePos standing(VoiceWorld.Where where) {
        return new NodePos(where.dim(), (int) Math.floor(where.x()), (int) Math.floor(where.y()) + 1,
                (int) Math.floor(where.z()));
    }

    private Object openSpeaker(VoiceBackend voice, NodePos block, UUID remote) {
        var level = world.level(block.dim());
        return level == null ? null : voice.openSpeaker(level, block, remote);
    }

    private Binding binding(ActiveCall call, ActiveCall.Party party) {
        var binding = bindings.get(party.hostId());
        return binding != null && binding.calls.contains(call.callId()) ? binding : null;
    }

    /** Whether both ends of a call can still reach each other. */
    private boolean path(ActiveCall call) {
        return reaches(call.first().hostId(), call.second().hostId(), call.callId())
                && reaches(call.second().hostId(), call.first().hostId(), call.callId());
    }

    private boolean reaches(int from, int to, String callId) {
        try {
            return engine.phones().reaches(from, to, callId);
        } catch (NetException e) {
            return false;
        }
    }
}
