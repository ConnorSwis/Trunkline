package dev.trunkline.mod.rack;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.TrunklineConfig;
import dev.trunkline.mod.block.DeviceBlock;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.net.Positions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Server racks keep their own chunk running with an expiring ticket (radius 1) which is renewed while the rack
 * is allowed to work, so any failure releases the chunk. Older racks win when a quota is reached; racks nobody
 * owns count only toward the server's quota. The list is
 * saved with the network and restored when the server starts. Methods are thread safe; ticket changes happen on
 * the server thread.
 */
public final class RackManager {
    public static final TicketType<BlockPos> TICKET =
            TicketType.create("trunkline_rack", Comparator.comparingLong(BlockPos::asLong), 100);
    private static final int RADIUS = 1;
    private static final int RENEW_TICKS = 20;
    private static final UUID NOBODY = new UUID(0, 0);

    /** {@code reason} is English, for programs and logs; {@code key} translates it for players. */
    public record Status(boolean active, String reason, String key) {
        public Component text() {
            return Component.translatableWithFallback(key, reason);
        }

        static Status of(boolean active, String key) {
            return new Status(active, REASONS.get(key), "diag.trunkline.rack." + key);
        }
    }

    private static final Map<String, String> REASONS = Map.of(
            "starting", "starting",
            "loading", "loading its chunk",
            "off", "rack loading is turned off on this server",
            "disabled", "disabled by an operator",
            "dimension", "not allowed in this dimension",
            "away", "owner has been away too long",
            "chunk", "this chunk already has a working rack",
            "owner_limit", "owner's rack limit reached",
            "server_limit", "server rack limit reached");

    public record Rack(NodePos pos, UUID owner, DeviceId device, boolean enabled, boolean active, String status,
            long loadedTicks, Component statusText, int maxInterfaces) {
    }

    private static final class Record {
        UUID owner;
        final DeviceId device;
        boolean enabled = true;
        long ownerSeen = System.currentTimeMillis();
        long loadedTicks;
        boolean ticketed;
        /** Interfaces this rack's chunk may connect instead of the configured number, or 0. */
        int interfaces;
        Status status = Status.of(false, "starting");
        /** A player is near enough to run the chunk without the rack. */
        boolean attended;

        Record(UUID owner, DeviceId device) {
            this.owner = owner;
            this.device = device;
        }
    }

    private final MinecraftServer server;
    private final TrunklineConfig.Racks config;
    private final Map<NodePos, Record> racks = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();

    private boolean restored;

    public RackManager(MinecraftServer server, TrunklineConfig.Racks config) {
        this.server = server;
        this.config = config;
    }

    /** Registers a rack, or gives an unowned one its owner. */
    public synchronized Status add(NodePos pos, UUID owner) {
        var record = racks.get(pos);
        if (record == null) {
            record = new Record(owner == null ? NOBODY : owner,
                    new DeviceId(0x0200_0000_0000L | random.nextLong() & 0x00FF_FFFF_FFFFL));
            racks.put(pos, record);
        } else if (owner != null) {
            record.owner = owner;
            record.ownerSeen = System.currentTimeMillis();
        }
        update();
        return record.status;
    }

    public synchronized void remove(NodePos pos) {
        var record = racks.remove(pos);
        if (record == null) return;
        release(pos, record);
        update();
    }

    public synchronized boolean setEnabled(NodePos pos, boolean enabled) {
        var record = racks.get(pos);
        if (record == null) return false;
        record.enabled = enabled;
        update();
        return true;
    }

    public synchronized Rack get(NodePos pos) {
        var record = racks.get(pos);
        return record == null ? null : view(pos, record);
    }

    public synchronized List<Rack> list() {
        var out = new ArrayList<Rack>();
        racks.forEach((pos, record) -> out.add(view(pos, record)));
        return out;
    }

    private Rack view(NodePos pos, Record record) {
        return new Rack(pos, record.owner, record.device, record.enabled, record.status.active(),
                record.status.reason(), record.loadedTicks, record.status.text(), limit(record));
    }

    private int limit(Record record) {
        return record.interfaces > 0 ? record.interfaces : config.maxInterfaces;
    }

    /** For operator built networks which need more interfaces in one chunk than players get. */
    public synchronized void allowInterfaces(NodePos pos, int count) {
        var record = racks.get(pos);
        if (record != null) record.interfaces = count;
    }

    /**
     * How many interfaces the chunk of {@code pos} may connect, or -1 for no limit: no working rack there, or a
     * player near. The limit is on what a rack alone keeps running, so that adding one never takes anything away.
     */
    public synchronized int interfaceLimit(NodePos pos) {
        for (var entry : racks.entrySet()) {
            var rack = entry.getKey();
            if (entry.getValue().status.active() && !entry.getValue().attended && rack.dim().equals(pos.dim()) && rack.x() >> 4 == pos.x() >> 4
                    && rack.z() >> 4 == pos.z() >> 4) {
                return limit(entry.getValue());
            }
        }
        return -1;
    }

    /** Drops records whose block is gone and adds racks the list does not know, for a loaded chunk. */
    public synchronized void reconcile(ServerLevel level, LevelChunk chunk) {
        var dim = level.dimension().location().toString();
        var chunkPos = chunk.getPos();
        for (var pos : List.copyOf(racks.keySet())) {
            if (!pos.dim().equals(dim) || pos.x() >> 4 != chunkPos.x || pos.z() >> 4 != chunkPos.z) continue;
            if (!(chunk.getBlockState(Positions.block(pos)).getBlock() instanceof DeviceBlock block
                    && block.type() == DeviceType.RACK)) {
                remove(pos);
            }
        }
        for (var entity : chunk.getBlockEntities().values()) {
            if (entity instanceof DeviceBlockEntity device && device.type() == DeviceType.RACK) {
                var pos = Positions.node(level, entity.getBlockPos());
                if (!racks.containsKey(pos)) add(pos, device.owner());
            }
        }
    }

    /** Decides which racks work, oldest first, and takes or drops their tickets. */
    private void update() {
        var perOwner = new HashMap<UUID, Integer>();
        var chunks = new HashSet<String>();
        int total = 0;
        long now = System.currentTimeMillis();
        for (var entry : racks.entrySet()) {
            var pos = entry.getKey();
            var record = entry.getValue();
            var chunk = pos.dim() + "," + (pos.x() >> 4) + "," + (pos.z() >> 4);
            String refused = !config.enabled ? "off"
                    : !record.enabled ? "disabled"
                    : !config.dimensions.isEmpty() && !config.dimensions.contains(pos.dim()) ? "dimension"
                    : config.offlineExpiryHours > 0 && now - record.ownerSeen > config.offlineExpiryHours * 3_600_000L
                            ? "away"
                    : chunks.contains(chunk) ? "chunk"
                    : config.maxPerPlayer >= 0 && !record.owner.equals(NOBODY)
                            && perOwner.getOrDefault(record.owner, 0) >= config.maxPerPlayer ? "owner_limit"
                    : config.maxGlobal >= 0 && total >= config.maxGlobal ? "server_limit"
                    : null;
            if (refused != null) {
                release(pos, record);
                record.status = Status.of(false, refused);
                continue;
            }
            chunks.add(chunk);
            perOwner.merge(record.owner, 1, Integer::sum);
            total++;
            record.status = Status.of(true, "loading");
            if (!record.ticketed) take(pos, record);
        }
    }

    private boolean attended(NodePos pos) {
        var level = level(pos);
        if (level == null) return false;
        var chunk = new ChunkPos(Positions.block(pos));
        int near = server.getPlayerList().getSimulationDistance();
        return level.players().stream().anyMatch(player -> player.chunkPosition().getChessboardDistance(chunk) <= near);
    }

    private ServerLevel level(NodePos pos) {
        return server.getLevel(Positions.dimension(pos));
    }

    private void take(NodePos pos, Record record) {
        var level = level(pos);
        if (level == null) return; // tried again on the next renewal
        var block = Positions.block(pos);
        level.getChunkSource().addRegionTicket(TICKET, new ChunkPos(block), RADIUS, block);
        record.ticketed = true;
    }

    private void release(NodePos pos, Record record) {
        var level = level(pos);
        if (record.ticketed && level != null) {
            var block = Positions.block(pos);
            level.getChunkSource().removeRegionTicket(TICKET, new ChunkPos(block), RADIUS, block);
        }
        record.ticketed = false;
    }

    public synchronized void tick(int tickCount) {
        if (racks.isEmpty()) return;
        // Restored racks get their tickets on the first tick after the server starts.
        boolean renew = !restored || tickCount % RENEW_TICKS == 0;
        restored = true;
        if (renew) {
            long now = System.currentTimeMillis();
            for (var record : racks.values()) {
                if (server.getPlayerList().getPlayer(record.owner) != null) record.ownerSeen = now;
            }
            update();
            racks.forEach((pos, record) -> record.attended = attended(pos));
        }
        racks.forEach((pos, record) -> {
            if (!record.status.active()) return;
            var level = level(pos);
            if (level == null) return;
            // Without this, block entities stop 15 seconds after the last player leaves the dimension.
            level.resetEmptyTime();
            if (renew) take(pos, record);
            record.loadedTicks++;
        });
    }

    public synchronized CompoundTag save() {
        var list = new ListTag();
        racks.forEach((pos, record) -> {
            var tag = new CompoundTag();
            tag.putString("pos", pos.toString());
            tag.putUUID("owner", record.owner);
            tag.putLong("device", record.device.value());
            tag.putBoolean("enabled", record.enabled);
            tag.putLong("ownerSeen", record.ownerSeen);
            if (record.interfaces > 0) tag.putInt("interfaces", record.interfaces);
            list.add(tag);
        });
        var out = new CompoundTag();
        out.put("racks", list);
        return out;
    }

    /**
     * Restores the list; tickets are taken on the first tick, when every dimension exists. Every entry is checked
     * before any is taken over, and a damaged one is refused as a whole.
     */
    public synchronized void load(CompoundTag stored) {
        var loaded = new LinkedHashMap<NodePos, Record>();
        for (var element : stored.getList("racks", Tag.TAG_COMPOUND)) {
            var tag = (CompoundTag) element;
            if (!tag.hasUUID("owner") || !tag.contains("pos", Tag.TAG_STRING)) {
                throw new IllegalArgumentException("damaged rack entry " + tag);
            }
            var record = new Record(tag.getUUID("owner"), new DeviceId(tag.getLong("device")));
            record.enabled = tag.getBoolean("enabled");
            record.ownerSeen = tag.getLong("ownerSeen");
            record.interfaces = tag.getInt("interfaces");
            loaded.put(NodePos.parse(tag.getString("pos")), record);
        }
        racks.putAll(loaded);
    }
}
