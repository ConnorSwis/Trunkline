package dev.trunkline.mod.net;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.graph.Topology;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlock;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.block.Lights;
import dev.trunkline.mod.block.TowerMastBlock;
import dev.trunkline.mod.lamp.SignalLampBlock;
import dev.trunkline.mod.fax.FaxBlockEntity;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.locker.LockerData;
import dev.trunkline.mod.phone.PhoneManager;
import dev.trunkline.mod.relay.NetworkRelayBlockEntity;
import dev.trunkline.mod.tap.CableTapBlockEntity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Sets the {@code lights} state of the devices in loaded chunks and remembers what is wrong with each
 * ({@link Conditions}). Each device is looked at once every
 * {@link #PERIOD} ticks, all those of one chunk column in the same tick, so its lights change at most once a second
 * and busy lasts for {@link #BUSY_LOOKS} looks after the last traffic. Busy means that the engine's frame counters of the
 * device moved since the last look. The same look sets the other facts a device shows ({@link DeviceStates}). The
 * change is sent to clients only: no neighbour updates, and the chunk is not marked for saving because of it (a
 * stale state from disk is corrected at the next look). Server thread only.
 */
public final class StatusLights {
    public static final int PERIOD = 20;
    /** How many looks after the last traffic a device still shows busy. */
    public static final int BUSY_LOOKS = 3;
    private static final long UNKNOWN = -1;

    private static final class Seen {
        /** Frames counted at the last look. */
        long frames = UNKNOWN;
        final Conditions.Wait wait = new Conditions.Wait();
        /** How many looks, this one included, may still show busy. */
        int busy;
        Conditions.Condition condition;
    }

    private final NetworkService service;
    private final List<Map<NodePos, Seen>> slots = new ArrayList<>();
    /** The engine's segments, asked for once for every look at a slot. */
    private Topology topology;

    StatusLights(NetworkService service) {
        this.service = service;
        for (int i = 0; i < PERIOD; i++) slots.add(new LinkedHashMap<>());
    }

    private Map<NodePos, Seen> slot(NodePos pos) {
        return slots.get(slotOf(pos));
    }

    /**
     * The tick of each {@link #PERIOD} in which a device is looked at. All of one chunk column share it, so that
     * clients rebuild its sections once for all the lights which changed, not once for each tick they were spread on.
     */
    static int slotOf(NodePos pos) {
        return Math.floorMod(Objects.hash(pos.dim(), pos.x() >> 4, pos.z() >> 4), PERIOD);
    }

    /** A block with lights was placed or loaded. */
    void watch(NodePos pos) {
        slot(pos).putIfAbsent(pos, new Seen());
    }

    void forget(NodePos pos) {
        slot(pos).remove(pos);
    }

    /** What was wrong with the device at {@code pos} at the last look, or null. */
    public Conditions.Condition condition(NodePos pos) {
        var seen = slot(pos).get(pos);
        return seen == null ? null : seen.condition;
    }

    void tick(long tick) {
        look(slots.get((int) Math.floorMod(tick, (long) PERIOD)), tick);
    }

    /** Looks at every device at once. For tests and measurements. */
    public void checkAll() {
        service.engine().settle();
        for (var slot : slots) look(slot, service.server().getTickCount());
    }

    private void look(Map<NodePos, Seen> slot, long tick) {
        if (slot.isEmpty()) return;
        topology = service.engine().topology();
        var entries = slot.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            var pos = entry.getKey();
            var level = service.server().getLevel(Positions.dimension(pos));
            if (level == null) continue;
            var block = Positions.block(pos);
            var chunk = level.getChunkSource().getChunkNow(block.getX() >> 4, block.getZ() >> 4);
            // A chunk which is not ticking does not tell its watchers of changes, so it is left as it is.
            if (chunk == null || !chunk.getFullStatus().isOrAfter(FullChunkStatus.BLOCK_TICKING)) {
                entry.getValue().frames = UNKNOWN;
                entry.getValue().wait.since = -1;
                entry.getValue().busy = 0;
                continue;
            }
            var state = chunk.getBlockState(block);
            if (!state.hasProperty(Lights.PROPERTY)) {
                entries.remove();
                continue;
            }
            boolean first = entry.getValue().frames == UNKNOWN;
            var lights = lights(level, pos, state, entry.getValue(), tick);
            // Lights and facts together: one change of the block for a look.
            var next = facts(level, pos, block, state.setValue(Lights.PROPERTY, lights));
            DeviceStates.show(level, block, state, next);
            if (first || lights != state.getValue(Lights.PROPERTY)) SignalLampBlock.follow(level, block);
        }
    }

    /** What the device shows of itself besides its lights. */
    private BlockState facts(ServerLevel level, NodePos pos, BlockPos at, BlockState state) {
        var block = state.getBlock();
        if (block instanceof TowerMastBlock) {
            return state.setValue(DeviceStates.TOP, !level.getBlockState(at.above()).is(ModContent.TOWER_MAST));
        }
        if (!(block instanceof DeviceBlock device)) return state;
        var engine = service.engine();
        var spec = engine.node(pos);
        switch (device.type()) {
            case ROUTER -> {
                int links = 0;
                for (var face : Face.values()) {
                    if (spec != null && peers(new PortRef(pos, face.ordinal()))) links++;
                }
                state = state.setValue(DeviceStates.LINKS, Math.min(4, links));
                state = hardware(state, spec, pos);
            }
            case SWITCH -> {
                int devices = spec == null ? 0 : engine.segmentOf(pos).devices().size();
                state = state.setValue(DeviceStates.LINKS,
                        devices == 0 ? 0 : devices <= 2 ? 1 : devices <= 5 ? 2 : devices <= 9 ? 3 : 4);
                state = hardware(state, spec, pos);
            }
            case ACCESS_POINT, TOWER -> {
                state = state.setValue(DeviceStates.SECURED,
                        spec != null && !spec.attribute(DeviceSettings.KEY).isEmpty());
                state = state.setValue(DeviceStates.CLIENTS,
                        DeviceStates.Clients.of(spec == null ? 0 : engine.clients(pos).size()));
            }
            case NIC -> state = state.setValue(DeviceStates.COMPUTER, engine.hasRunningComputer(pos));
            case RACK -> {
                var rack = service.racks().get(pos);
                int kept = rack != null && rack.active() ? computers(engine, pos) : 0;
                state = state.setValue(DeviceStates.LOAD,
                        kept == 0 ? 0 : kept == 1 ? 1 : kept <= 3 ? 2 : kept <= 7 ? 3 : 4);
            }
            case BACKBONE -> state = state.setValue(DeviceStates.LINK, link(engine, spec));
            case RELAY -> {
                if (level.getBlockEntity(at) instanceof NetworkRelayBlockEntity relay) {
                    state = state.setValue(DeviceStates.POWERED, relay.powered());
                }
            }
            case PHONE -> {
                if (spec != null && level.getBlockEntity(at) instanceof DeviceBlockEntity phone) {
                    var phones = engine.phones();
                    state = state.setValue(DeviceStates.CALL, PhoneManager.callOf(phones.calls(phones.hostId(pos))))
                            .setValue(DeviceStates.NOTICE, phone.notice());
                }
            }
            case FAX -> {
                if (level.getBlockEntity(at) instanceof FaxBlockEntity fax) {
                    state = state.setValue(DeviceStates.PAPER, fax.hasPaper())
                            .setValue(DeviceStates.TRAY, fax.pageInTray());
                }
            }
            case LOCKER -> {
                if (level.getBlockEntity(at) instanceof LockerBlockEntity locker) {
                    var record = LockerData.get(service.server()).find(pos);
                    for (int slot = 0; slot < DeviceStates.SLOTS.size(); slot++) {
                        state = state.setValue(DeviceStates.SLOTS.get(slot),
                                !locker.contents().empty(slot) || record != null && record.book.used(slot));
                    }
                }
            }
            default -> {
            }
        }
        return state;
    }

    private BlockState hardware(BlockState state, NodeSpec spec, NodePos pos) {
        var tier = spec == null ? "" : spec.attribute(DeviceSettings.TIER);
        return state.setValue(DeviceStates.TIER, DeviceStates.Tier.of(tier))
                .setValue(DeviceStates.SECURED, spec != null
                        && (service.engine().hasDevicePassword(pos) || service.engine().approval(pos)));
    }

    private static DeviceStates.Link link(NetEngine engine, NodeSpec spec) {
        var pair = spec == null ? "" : spec.attribute(DeviceSettings.PAIR);
        if (pair.isEmpty()) return DeviceStates.Link.ALONE;
        var partner = engine.node(NodePos.parse(pair));
        return engine.limits().backboneEnabled && partner != null && partner.kind() == spec.kind()
                && partner.attribute(DeviceSettings.PAIR).equals(spec.pos().toString())
                        ? DeviceStates.Link.UP : DeviceStates.Link.PAIRED;
    }

    /** The running computers behind the network interfaces of a rack's chunk. */
    private static int computers(NetEngine engine, NodePos rack) {
        int count = 0;
        for (var spec : engine.nodesInChunk(rack.dim(), rack.x() >> 4, rack.z() >> 4)) {
            if (spec.kind() == NodeKind.NIC && engine.hasRunningComputer(spec.pos())) count++;
        }
        return count;
    }

    private Lights lights(ServerLevel level, NodePos pos, BlockState state, Seen seen, long tick) {
        var block = state.getBlock();
        seen.condition = null;
        if (block instanceof TowerMastBlock) return mast(level, Positions.block(pos));
        if (!(block instanceof DeviceBlock device)) return Lights.OFF;
        var engine = service.engine();
        boolean working;
        long frames;
        if (device.type() == DeviceType.RACK) {
            var rack = service.racks().get(pos);
            working = rack != null && rack.active();
            seen.condition = Conditions.rack(rack);
            frames = working ? chunkFrames(engine, pos) : 0;
        } else {
            var spec = engine.node(pos);
            if (spec == null) return Lights.OFF;
            // Taps and relays have no computer of the engine's to start them: the look keeps them going.
            var entity = level.getBlockEntity(Positions.block(pos));
            if (entity instanceof CableTapBlockEntity tap) tap.ensure();
            if (entity instanceof NetworkRelayBlockEntity relay) relay.ensure();
            working = look(level, spec, device.type(), seen, tick);
            // A tap is busy with what it copies, which the frame counters do not show.
            frames = entity instanceof CableTapBlockEntity tap ? tap.copied() : frames(engine, pos);
        }
        boolean moved = seen.frames != UNKNOWN && frames > seen.frames;
        seen.frames = frames;
        var condition = seen.condition;
        if (condition != null && condition.level() == Lights.FAULT) return Lights.FAULT;
        // Traffic keeps the light flickering for a while, so that a chatty network does not change it each look.
        if (!working) seen.busy = 0;
        else if (moved || active(level, pos, device.type())) seen.busy = BUSY_LOOKS + 1;
        if (seen.busy > 0) {
            seen.busy--;
            return Lights.BUSY;
        }
        if (condition != null) return Lights.SETUP;
        return working ? Lights.IDLE : Lights.OFF;
    }

    /**
     * Whether something else is really at the other end (not just a cable which leads nowhere), and what is wrong
     * with the device. A device with nothing plugged in is dark, not wrong.
     */
    private boolean look(ServerLevel level, NodeSpec spec, DeviceType type, Seen seen, long tick) {
        var engine = service.engine();
        var pos = spec.pos();
        if (spec.kind() == NodeKind.ROUTER) {
            boolean linked = false;
            for (var face : Face.values()) linked |= peers(new PortRef(pos, face.ordinal()));
            if (linked) {
                seen.condition = Conditions.router(service, spec, i -> peers(new PortRef(pos, i)), seen.wait, tick);
            }
            return linked;
        }
        boolean cabled = peers(PortRef.device(pos));
        switch (type) {
            case NIC -> {
                if (!cabled) {
                    seen.wait.since = -1;
                    return false;
                }
                seen.condition = Conditions.nic(service, pos, seen.wait, tick);
                // An interface without a running computer does not work.
                return engine.hasRunningComputer(pos);
            }
            case ACCESS_POINT, TOWER -> {
                boolean linked = cabled || !engine.clients(pos).isEmpty();
                if (linked) seen.condition = Conditions.radio(engine, pos);
                return linked;
            }
            case BACKBONE -> seen.condition = Conditions.backbone(engine, spec, cabled);
            case REGISTRY -> {
                if (cabled) seen.condition = Conditions.registry(engine, pos);
            }
            case TAP -> {
                if (cabled && !CableTapBlockEntity.enabled()) seen.condition = Conditions.Condition.setup("tap_off");
                return cabled;
            }
            case RELAY -> {
                return cabled;
            }
            case LOCKER -> {
                // Cable or Wi-Fi: the light is on once it has an address.
                return cabled || service.lockers().online(pos);
            }
            case PHONE, FAX -> {
                var fax = level.getBlockEntity(Positions.block(pos)) instanceof FaxBlockEntity machine ? machine : null;
                seen.condition = Conditions.phone(service, pos, type, fax, cabled, seen.wait, tick);
                return cabled && engine.hasRunningComputer(pos);
            }
            default -> {
            }
        }
        // The registry's interface is a computer of its own.
        return cabled && (!spec.kind().isLeaf() || engine.hasRunningComputer(pos));
    }

    private boolean peers(PortRef port) {
        var segment = topology.segmentOf(port);
        return segment != null && topology.linked(port)
                && segment.members.stream().anyMatch(other -> !other.pos().equals(port.pos()));
    }

    private static long frames(NetEngine engine, NodePos pos) {
        try {
            var traffic = engine.deviceCounters(pos);
            return traffic.rxPackets() + traffic.txPackets();
        } catch (NetException e) {
            return 0;
        }
    }

    /** A rack has no connection of its own: it shows the traffic of the network interfaces it keeps running. */
    private static long chunkFrames(NetEngine engine, NodePos rack) {
        long sum = 0;
        for (var spec : engine.nodesInChunk(rack.dim(), rack.x() >> 4, rack.z() >> 4)) {
            if (spec.kind() == NodeKind.NIC) sum += frames(engine, spec.pos());
        }
        return sum;
    }

    /** Work which the frame counters do not show: a call in progress, or a page being printed. */
    private boolean active(ServerLevel level, NodePos pos, DeviceType type) {
        if (type == DeviceType.PHONE) {
            var phones = service.engine().phones();
            return phones.status(phones.hostId(pos)).state() == PhoneState.ACTIVE;
        }
        return type == DeviceType.FAX && level.getBlockEntity(Positions.block(pos)) instanceof FaxBlockEntity fax
                && fax.printer().equals("printing");
    }

    /** Only the top mast of a stack has the aviation light, and it follows the tower underneath. */
    private static Lights mast(ServerLevel level, BlockPos pos) {
        if (level.getBlockState(pos.above()).is(ModContent.TOWER_MAST)) return Lights.OFF;
        var below = pos.below();
        while (level.getBlockState(below).is(ModContent.TOWER_MAST)) below = below.below();
        var state = level.getBlockState(below);
        return state.is(ModContent.RADIO_TOWER) ? state.getValue(Lights.PROPERTY) : Lights.OFF;
    }
}
