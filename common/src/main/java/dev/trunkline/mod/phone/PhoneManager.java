package dev.trunkline.mod.phone;

import dan200.computercraft.api.component.ComputerComponents;
import dan200.computercraft.api.pocket.IPocketAccess;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.phone.CallInfo;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.core.phone.PhoneStatus;
import dev.trunkline.core.phone.Phones;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.block.PhoneBlock;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.mod.voice.VoiceBridge;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;

/**
 * Everything about telephones that needs the world: ringing, who is at which phone, and consent. Consent (an
 * open microphone) is granted only here, by a player using a phone block or clicking the prompt for the pocket
 * computer they hold, and it is withdrawn as soon as that player no longer is at the phone. Server thread only.
 */
public final class PhoneManager {
    /** How far a player may be from a phone block they are talking on. */
    public static final double REACH = 8;
    /** A call whose user walked away is kept this long before it is ended. */
    public static final int PARK_TICKS = 600;
    private static final int RING_EVERY = 30;

    private static final class Use {
        final UUID player;
        final int host;
        /** The calls this player took up. */
        final Set<String> calls = new LinkedHashSet<>();
        long parkedAt = -1;

        Use(UUID player, int host) {
            this.player = player;
            this.host = host;
        }
    }

    private static final class Pocket {
        String callId;
        UUID consenter;
        String prompted;
        IPocketAccess access;
        boolean lit;
    }

    private record Token(UUID player, int computerId, String callId) {
    }

    private final NetworkService service;
    private final Set<NodePos> blocks = new LinkedHashSet<>();
    private final Map<NodePos, Use> users = new HashMap<>();
    /** The calls which were ringing at each phone block at the last tick. */
    private final Map<NodePos, Set<String>> rung = new HashMap<>();
    /** Phones with a missed call which their block entity has not been told of, while unloaded. */
    private final Set<NodePos> missed = new LinkedHashSet<>();
    private final Map<Integer, Pocket> pockets = new HashMap<>();
    private final Map<String, Token> tokens = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private long now;

    public PhoneManager(NetworkService service) {
        this.service = service;
    }

    private Phones phones() {
        return service.engine().phones();
    }

    /** A phone block was placed or loaded: its telephone must run to be rung. */
    public void blockPresent(NodePos pos) {
        phones().hostId(pos);
        blocks.add(pos);
    }

    public void blockRemoved(NodePos pos) {
        blocks.remove(pos);
        rung.remove(pos);
        missed.remove(pos);
        forget(pos);
    }

    /** Nobody is on this phone any more: its audio stops at once. */
    private void forget(NodePos pos) {
        var use = users.remove(pos);
        if (use != null) VoiceBridge.get().release(use.host);
    }

    /**
     * The given player is now the voice on this phone. If the voice layer will not have them there, the
     * microphone is closed again.
     */
    private boolean pickUp(ServerPlayer player, NodePos pos, int host, String callId) {
        var use = users.get(pos);
        if (use == null || !use.player.equals(player.getUUID())) {
            users.put(pos, use = new Use(player.getUUID(), host));
        }
        var voice = VoiceBridge.get();
        if (!voice.pickUp(host, callId, player.getUUID(), pos)) {
            phones().revokeConsent(host, callId);
            return false;
        }
        use.calls.add(callId);
        use.parkedAt = -1;
        if (entity(pos) instanceof DeviceBlockEntity device) voice.setSpeaker(host, player.getUUID(), device.speaker());
        return true;
    }

    private Object entity(NodePos pos) {
        var level = service.server().getLevel(Positions.dimension(pos));
        return level == null ? null : level.getBlockEntity(Positions.block(pos));
    }

    /** Refused while somebody else is talking on the phone: it is their microphone. */
    public void mute(ServerPlayer player, NodePos pos, boolean muted) {
        requireFree(player, pos);
        phones().mute(phones().hostId(pos), muted);
    }

    /** Switches a phone block's speaker; refused while somebody else is talking on it. */
    public void setSpeaker(ServerPlayer player, NodePos pos, boolean on) {
        requireFree(player, pos);
        if (entity(pos) instanceof DeviceBlockEntity device) device.setSpeaker(on);
        VoiceBridge.get().setSpeaker(phones().hostId(pos), player.getUUID(), on);
    }

    /** The player whose microphone belongs to a party of a call, or null. For the voice layer. */
    public UUID playerOf(int hostId) {
        if (hostId >= Phones.HANDHELD_HOSTS) {
            var cells = dev.trunkline.mod.cell.CellService.current();
            return cells == null ? null : cells.consenter(hostId);
        }
        if (hostId >= 0) {
            var pocket = pockets.get(hostId);
            return pocket == null ? null : pocket.consenter;
        }
        for (var entry : users.entrySet()) {
            if (phones().hostId(entry.getKey()) == hostId) return entry.getValue().player;
        }
        return null;
    }

    // ---- phone blocks: each method is a native action of the given player ----

    private boolean talking(Use use) {
        return phones().calls(use.host).stream().anyMatch(c -> use.calls.contains(c.callId()));
    }

    private void requireFree(ServerPlayer player, NodePos pos) {
        var use = users.get(pos);
        if (use == null || use.player.equals(player.getUUID())) return;
        if (talking(use)) throw new NetException("in_use", "someone else is using this phone");
    }

    /**
     * A click of this player on one of the phone's calls ({@link CallControl}); false if that call is gone or has
     * changed. Call it only for a native action of this player.
     */
    public boolean control(ServerPlayer player, NodePos pos, PhoneAction action) {
        // Turning a call away opens no microphone, so it needs nobody's permission.
        boolean away = action instanceof PhoneAction.Decline;
        if (!away) requireFree(player, pos);
        // A call which somebody at the phone turned away was not missed.
        if (away) rung.remove(pos);
        int host = phones().hostId(pos);
        var use = users.get(pos);
        if (!away && (use == null || !use.player.equals(player.getUUID()))) {
            // What somebody else agreed to on this phone does not pass to whoever clicks now.
            phones().revokeAllConsent(host);
        }
        if (!CallControl.apply(phones(), host, action)) return false;
        if (away) return true;
        var calls = phones().calls(host);
        if (calls.isEmpty()) {
            forget(pos);
            return true;
        }
        for (var call : calls) {
            if (!call.consented() || call.state() == PhoneState.RINGING_IN) continue;
            var now = users.get(pos);
            boolean known = now != null && now.player.equals(player.getUUID()) && now.calls.contains(call.callId());
            if (!known || action instanceof PhoneAction.Resume r && r.callId().equals(call.callId())) {
                pickUp(player, pos, host, call.callId());
            }
        }
        return true;
    }

    public void dial(ServerPlayer player, NodePos pos, String target) {
        control(player, pos, new PhoneAction.Dial(target));
    }

    /** {@code callId} is the call the player was shown. */
    public boolean answer(ServerPlayer player, NodePos pos, String callId) {
        return control(player, pos, new PhoneAction.Answer(callId));
    }

    /** Takes up a call again, or opens the microphone for a call a program dialled. */
    public boolean resume(ServerPlayer player, NodePos pos, String callId) {
        return control(player, pos, new PhoneAction.Resume(callId));
    }

    public boolean decline(NodePos pos, String callId) {
        rung.remove(pos);
        return phones().decline(phones().hostId(pos), callId);
    }

    /** Ends every call of this phone: its user is gone. */
    public void hangup(NodePos pos) {
        phones().hangupAll(phones().hostId(pos));
        forget(pos);
    }

    // ---- pocket phones ----

    private static ServerPlayer holder(IPocketAccess access) {
        return access.getEntity() instanceof ServerPlayer player && player.isAlive() && !player.hasDisconnected()
                ? player : null;
    }

    private IPocketAccess pocketAccess(int computerId) {
        var computer = service.computers().get(computerId);
        return computer == null ? null : computer.getComponent(ComputerComponents.POCKET);
    }

    /** The token in a prompt, if it was given to this player and they still hold that phone. */
    private Token token(ServerPlayer player, String value) {
        var token = tokens.get(value);
        if (token == null || !token.player().equals(player.getUUID())) return null;
        var access = pocketAccess(token.computerId());
        return access != null && holder(access) == player ? token : null;
    }

    private boolean consent(ServerPlayer player, Token token) {
        if (!VoiceBridge.get().pickUp(token.computerId(), token.callId(), player.getUUID(), null)) {
            phones().revokeConsent(token.computerId(), token.callId());
            return false;
        }
        var pocket = pockets.computeIfAbsent(token.computerId(), id -> new Pocket());
        pocket.callId = token.callId();
        pocket.consenter = player.getUUID();
        return true;
    }

    public boolean answerPocket(ServerPlayer player, String value) {
        var token = token(player, value);
        return token != null && phones().answer(token.computerId(), token.callId()) && consent(player, token);
    }

    public boolean confirmPocket(ServerPlayer player, String value) {
        var token = token(player, value);
        return token != null && phones().confirm(token.computerId(), token.callId()) && consent(player, token);
    }

    public boolean declinePocket(ServerPlayer player, String value) {
        var token = token(player, value);
        return token != null && phones().decline(token.computerId(), token.callId());
    }

    /** The pocket computers this player holds which have a call. */
    public List<Integer> callsHeldBy(ServerPlayer player) {
        return service.computers().keySet().stream().sorted().filter(id -> {
            var access = pocketAccess(id);
            if (access == null || holder(access) != player) return false;
            var state = phones().status(id).state();
            return state != PhoneState.IDLE && state != PhoneState.ENDED && state != PhoneState.BUSY;
        }).toList();
    }

    public int hangupPockets(ServerPlayer player) {
        var held = callsHeldBy(player);
        held.forEach(phones()::hangup);
        return held.size();
    }

    public int mutePockets(ServerPlayer player, boolean muted) {
        var held = callsHeldBy(player);
        held.forEach(id -> phones().mute(id, muted));
        return held.size();
    }

    /** Sends the prompts again; returns how many calls there are. */
    public int remind(ServerPlayer player) {
        var held = callsHeldBy(player);
        for (int id : held) prompt(player, id, phones().status(id));
        return held.size();
    }

    // ---- tick ----

    public void tick(long tick) {
        now = tick;
        for (var pos : List.copyOf(blocks)) tickBlock(pos);
        for (int id : List.copyOf(service.computers().keySet())) tickPocket(id);
        pockets.entrySet().removeIf(entry -> {
            if (service.computers().containsKey(entry.getKey())) return false;
            unlight(entry.getValue());
            return true;
        });
        tokens.values().removeIf(token -> !service.computers().containsKey(token.computerId())
                || !token.callId().equals(phones().status(token.computerId()).callId()));
    }

    private void tickBlock(NodePos pos) {
        var level = service.server().getLevel(Positions.dimension(pos));
        if (level == null) return;
        int host;
        try {
            host = phones().hostId(pos);
        } catch (NetException e) {
            blocks.remove(pos); // no longer a phone in the network
            forget(pos);
            return;
        }
        var calls = phones().calls(host);
        var block = Positions.block(pos);
        noteMissed(pos, calls);
        if (level.isLoaded(block)) show(level, pos, block, calls);
        var use = users.get(pos);
        if (use == null) return;
        if (!talking(use)) {
            forget(pos);
            return;
        }
        var player = service.server().getPlayerList().getPlayer(use.player);
        if (player == null || !player.isAlive() || player.hasDisconnected()) {
            hangup(pos);
            return;
        }
        boolean near = player.serverLevel() == level
                && player.position().distanceToSqr(block.getCenter()) <= REACH * REACH;
        if (use.parkedAt >= 0 && calls.stream().anyMatch(c -> c.consented())) use.parkedAt = -1;
        if (!near && use.parkedAt < 0) {
            phones().revokeAllConsent(host);
            // Parked, not hung up: the voice layer must let go before it finds them out of range.
            VoiceBridge.get().release(host);
            use.parkedAt = now;
            player.sendSystemMessage(Component.translatable("phone.trunkline.parked", PARK_TICKS / 20));
        } else if (use.parkedAt >= 0 && now - use.parkedAt >= PARK_TICKS) {
            hangup(pos);
            player.sendSystemMessage(Component.translatable("phone.trunkline.parked_ended"));
        }
    }

    /** A call which stopped ringing without being taken up was missed. */
    private void noteMissed(NodePos pos, List<CallInfo> calls) {
        var ringing = new LinkedHashSet<String>();
        for (var call : calls) {
            if (call.state() == PhoneState.RINGING_IN) ringing.add(call.callId());
        }
        var before = ringing.isEmpty() ? rung.remove(pos) : rung.put(pos, ringing);
        if (before == null) return;
        for (var id : before) {
            if (!ringing.contains(id) && calls.stream().noneMatch(c -> c.callId().equals(id)
                    && (c.state() == PhoneState.ACTIVE || c.state() == PhoneState.DIALING
                            || c.state() == PhoneState.RINGING_OUT))) {
                missed.add(pos);
            }
        }
    }

    /** What the block of a phone with these calls shows. */
    public static DeviceStates.Call callOf(List<CallInfo> calls) {
        if (calls.stream().anyMatch(c -> c.state() == PhoneState.RINGING_IN)) return DeviceStates.Call.RINGING;
        return calls.stream().anyMatch(c -> c.state() == PhoneState.ACTIVE)
                ? DeviceStates.Call.ACTIVE : DeviceStates.Call.IDLE;
    }

    /** Rings at once, without waiting for the look at the lights. */
    private void show(ServerLevel level, NodePos node, BlockPos pos, List<CallInfo> calls) {
        var state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof PhoneBlock)
                || !(level.getBlockEntity(pos) instanceof DeviceBlockEntity entity)) {
            return;
        }
        if (missed.remove(node)) entity.setNotice(true);
        var call = callOf(calls);
        DeviceStates.show(level, pos, state,
                state.setValue(DeviceStates.CALL, call).setValue(DeviceStates.NOTICE, entity.notice()));
        if (call == DeviceStates.Call.RINGING && now % RING_EVERY == 0) {
            level.playSound(null, pos, SoundEvents.NOTE_BLOCK_BELL.value(), SoundSource.BLOCKS, 2.0F, 1.5F);
        }
    }

    private void unlight(Pocket pocket) {
        if (pocket.lit && pocket.access != null) pocket.access.setLight(-1);
        pocket.lit = false;
    }

    private void tickPocket(int computerId) {
        var access = pocketAccess(computerId);
        if (access == null) return;
        var status = phones().status(computerId);
        var pocket = pockets.get(computerId);
        if (status.callId() == null || status.state() == PhoneState.ENDED || status.state() == PhoneState.BUSY) {
            if (pocket != null) {
                unlight(pocket);
                pockets.remove(computerId);
            }
            return;
        }
        if (pocket == null) pockets.put(computerId, pocket = new Pocket());
        pocket.access = access;
        if (!status.callId().equals(pocket.callId)) {
            pocket.callId = status.callId();
            pocket.consenter = null;
        }
        var player = holder(access);
        // Consent belongs to the person who gave it: a phone which changed hands is silent again.
        if (status.consented() && (player == null || !player.getUUID().equals(pocket.consenter))) {
            phones().revokeConsent(computerId, status.callId());
            VoiceBridge.get().release(computerId);
            pocket.consenter = null;
            pocket.prompted = null;
            status = phones().status(computerId);
        }
        boolean ringing = status.state() == PhoneState.RINGING_IN;
        if (ringing) {
            boolean on = now / 10 % 2 == 0;
            if (on != pocket.lit) {
                access.setLight(on ? 0xFFD040 : -1);
                pocket.lit = on;
            }
        } else {
            unlight(pocket);
        }
        if (player == null) {
            pocket.prompted = null;
            return;
        }
        if (ringing && now % RING_EVERY == 0) {
            player.playNotifySound(SoundEvents.NOTE_BLOCK_BELL.value(), SoundSource.PLAYERS, 1.0F, 1.5F);
        }
        if (!ringing && !status.awaitingConsent()) return;
        var key = status.callId() + (ringing ? " ring " : " open ") + player.getUUID();
        if (!key.equals(pocket.prompted)) {
            pocket.prompted = key;
            prompt(player, computerId, status);
        }
    }

    private String newToken(ServerPlayer player, int computerId, String callId) {
        var wanted = new Token(player.getUUID(), computerId, callId);
        for (var entry : tokens.entrySet()) {
            if (Objects.equals(entry.getValue(), wanted)) return entry.getKey();
        }
        var bytes = new byte[12];
        random.nextBytes(bytes);
        var value = HexFormat.of().formatHex(bytes);
        tokens.put(value, wanted);
        return value;
    }

    private static MutableComponent button(String key, ChatFormatting colour, String command) {
        return Component.translatable(key).withStyle(style -> style.withColor(colour).withBold(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command)));
    }

    /**
     * The prompt for a pocket phone. Its commands carry a token only this player has seen, so the other side of
     * a call cannot trick them into answering with a button of its own.
     */
    private void prompt(ServerPlayer player, int computerId, PhoneStatus status) {
        if (status.callId() == null) return;
        var who = status.peerAddress() == null ? status.peer() : status.peer() + " (" + status.peerAddress() + ")";
        // Who we rang is what we dialled; a caller is marked as proved or not.
        Object peer = "out".equals(status.direction()) ? who
                : Component.translatable(status.verified() ? "phone.trunkline.verified" : "phone.trunkline.unverified", who);
        if (status.state() == PhoneState.RINGING_IN) {
            var token = newToken(player, computerId, status.callId());
            player.sendSystemMessage(Component.translatable("phone.trunkline.incoming", computerId, peer)
                    .append(" ").append(button("phone.trunkline.accept", ChatFormatting.GREEN,
                            "/trunkline phone answer " + token))
                    .append(" ").append(button("phone.trunkline.decline", ChatFormatting.RED,
                            "/trunkline phone decline " + token)));
        } else if (status.awaitingConsent()) {
            var token = newToken(player, computerId, status.callId());
            player.sendSystemMessage(Component.translatable("phone.trunkline.confirm", computerId, peer)
                    .append(" ").append(button("phone.trunkline.open_mic", ChatFormatting.GREEN,
                            "/trunkline phone confirm " + token))
                    .append(" ").append(button("phone.trunkline.hangup", ChatFormatting.RED,
                            "/trunkline phone hangup")));
        } else {
            player.sendSystemMessage(Component.translatable("phone.trunkline.active", computerId, peer)
                    .append(" ").append(button("phone.trunkline.hangup", ChatFormatting.RED,
                            "/trunkline phone hangup")));
        }
    }

    /** Positions of the phones this server knows to exist. */
    public Set<NodePos> blocks() {
        return Set.copyOf(blocks);
    }
}
