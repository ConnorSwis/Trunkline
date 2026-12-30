package dev.trunkline.mod.tap;

import dan200.computercraft.api.peripheral.IPeripheral;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.tap.Tap;
import dev.trunkline.core.tap.TapPacket;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.device.DeviceState;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.util.ArrayDeque;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The capture of one cable tap: whether it runs, its filter, and the copied packets which wait to be read. The
 * queue is filled from whichever thread moved a packet, so it and the counters are guarded by this object; the
 * rest is the server thread's. Running and filter are saved, the queue is not.
 */
public final class CableTapBlockEntity extends DeviceBlockEntity {
    public static final int MAX_PACKETS = 256;
    public static final int MAX_BYTES = 256 * 1024;

    /** Empty strings and port 0 match anything. A host is matched as source or destination, a port likewise. */
    public record Filter(String proto, String host, int port) {
        public static final Filter ALL = new Filter("", "", 0);

        public Filter {
            proto = proto == null ? "" : proto.toLowerCase(Locale.ROOT);
            host = host == null ? "" : host;
            if (!proto.isEmpty() && !proto.equals("datagram") && !proto.equals("stream") && !proto.equals("icmp")
                    && !proto.equals("dhcp")) {
                proto = proto.equals("udp") ? "datagram" : proto.equals("tcp") ? "stream" : null;
                if (proto == null) throw new NetException("invalid", "a protocol is datagram, stream, icmp or dhcp");
            }
            if (host.length() > 64) throw new NetException("invalid", "a host is an address");
            if (port < 0 || port > 65535) throw new NetException("invalid", "a port is 1 to 65535");
        }

        boolean matches(TapPacket packet) {
            return (proto.isEmpty() || proto.equals(packet.proto()))
                    && (host.isEmpty() || host.equals(packet.src()) || host.equals(packet.dst()))
                    && (port == 0 || port == packet.srcPort() || port == packet.dstPort());
        }
    }

    public record Stats(long seen, long copied, long dropped, int queued, boolean running) {
    }

    private final ArrayDeque<TapPacket> queue = new ArrayDeque<>();
    private int queuedBytes;
    private long seen;
    private long copied;
    private long dropped;
    private boolean running;
    private Filter filter = Filter.ALL;
    private Tap tap;
    private long missedBefore;
    private TapPeripheral computers;

    public CableTapBlockEntity(BlockPos pos, BlockState state) {
        super(ModContent.TAP_ENTITY, pos, state);
    }

    @Override
    public IPeripheral peripheral() {
        if (computers == null && level != null && !level.isClientSide) computers = new TapPeripheral(this);
        return computers;
    }

    public boolean running() {
        return running;
    }

    public Filter filter() {
        return filter;
    }

    /** Whether the server allows taps at all ({@code tap.enabled}). */
    public static boolean enabled() {
        var service = NetworkService.current();
        return service != null && service.config().tap.enabled;
    }

    /** Starts copying, afresh if it already did. */
    public void start(Filter next) {
        if (!enabled()) throw new NetException("denied", "cable taps are turned off on this server");
        synchronized (this) {
            filter = next;
        }
        running = true;
        close();
        ensure();
        setChanged();
    }

    public void stop() {
        running = false;
        close();
        synchronized (this) {
            queue.clear();
            queuedBytes = 0;
        }
        setChanged();
    }

    /**
     * Makes the engine's tap agree with what this block should be doing. Called at each look at the lights, so that
     * a tap which was saved while running runs again once it is loaded.
     */
    public void ensure() {
        var service = NetworkService.current();
        if (!running || !enabled() || service.engine() == null || level == null) {
            close();
            return;
        }
        if (tap != null) return;
        var pos = Positions.node(level, getBlockPos());
        if (service.engine().node(pos) == null) return;
        try {
            tap = service.engine().tap(pos, this::packet);
        } catch (NetException e) {
            TrunklineMod.LOG.warn("Trunkline: the cable tap at {} cannot run: {}", pos, e.getMessage());
        }
    }

    private void close() {
        if (tap == null) return;
        long missed = tap.missed();
        tap.close();
        tap = null;
        synchronized (this) {
            missedBefore += missed;
        }
    }

    private void packet(TapPacket packet) {
        boolean first;
        synchronized (this) {
            seen++;
            if (!filter.matches(packet)) return;
            if (queue.size() >= MAX_PACKETS || queuedBytes + packet.data().length > MAX_BYTES) {
                dropped++;
                return;
            }
            first = queue.isEmpty();
            queue.add(packet);
            queuedBytes += packet.data().length;
            copied++;
        }
        var listener = computers;
        if (first && listener != null) listener.queued();
    }

    /** The oldest packet which waits, or null. */
    public synchronized TapPacket read() {
        var next = queue.poll();
        if (next != null) queuedBytes -= next.data().length;
        return next;
    }

    public synchronized long copied() {
        return copied;
    }

    public Stats stats() {
        long missed = tap == null ? 0 : tap.missed();
        synchronized (this) {
            return new Stats(seen + missed + missedBefore, copied, dropped + missed + missedBefore, queue.size(),
                    running);
        }
    }

    /** Nothing of a capture moves with the block; a reset stops it. */
    public DeviceState vaultPart() {
        return new DeviceState() {
            @Override
            public String section() {
                return "capture";
            }

            @Override
            public CompoundTag exportState(HolderLookup.Provider registries) {
                return new CompoundTag();
            }

            @Override
            public void importState(CompoundTag state, DeviceState.Move move, HolderLookup.Provider registries) {
            }

            @Override
            public boolean isDefault() {
                return true;
            }

            @Override
            public void reset() {
                CableTapBlockEntity.this.stop();
                filter = Filter.ALL;
            }
        };
    }

    @Override
    public void setRemoved() {
        close();
        super.setRemoved();
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (running) tag.putBoolean("running", true);
        if (!filter.equals(Filter.ALL)) {
            tag.putString("proto", filter.proto());
            tag.putString("host", filter.host());
            tag.putInt("port", filter.port());
        }
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        running = tag.getBoolean("running");
        try {
            filter = new Filter(tag.getString("proto"), tag.getString("host"), tag.getInt("port"));
        } catch (NetException e) {
            filter = Filter.ALL;
        }
    }
}
