package dev.trunkline.mod.net;

import net.minecraft.nbt.CompoundTag;

/**
 * Whether a snapshot of the network is worth writing: an idle world gives the same one at every world save but
 * for the engine's clock. The clock alone is written when it has run {@link #CLOCK_SLACK} ticks past the stored
 * one, so that what is measured against it cannot drift further than that over a crash, and always when the
 * server stops. Server thread only.
 */
final class SnapshotGate {
    static final long CLOCK_SLACK = 72_000;
    private static final String CLOCK = "now";

    private CompoundTag last;
    private long lastClock;

    /** {@code content} is kept to compare with, and must not be changed afterwards. */
    boolean worthWriting(CompoundTag content, boolean stopping) {
        long clock = clock(content);
        boolean write = !still(content).equals(last) || clock - lastClock >= CLOCK_SLACK
                || stopping && clock != lastClock;
        if (write) wrote(content);
        return write;
    }

    /** {@code content} was written some other way: later snapshots are compared with it. */
    void wrote(CompoundTag content) {
        last = still(content);
        lastClock = clock(content);
    }

    private static long clock(CompoundTag content) {
        return content.getCompound(NetworkData.NETWORK).getLong(CLOCK);
    }

    /** The snapshot without its clock. */
    private static CompoundTag still(CompoundTag content) {
        var still = without(content, NetworkData.NETWORK);
        still.put(NetworkData.NETWORK, without(content.getCompound(NetworkData.NETWORK), CLOCK));
        return still;
    }

    /** A compound of the same entries but one; the entries themselves are not copied. */
    private static CompoundTag without(CompoundTag tag, String left) {
        var out = new CompoundTag();
        for (var key : tag.getAllKeys()) {
            if (!key.equals(left)) out.put(key, tag.get(key));
        }
        return out;
    }
}
