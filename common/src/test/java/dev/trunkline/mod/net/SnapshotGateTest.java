package dev.trunkline.mod.net;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

/** An idle world must not rewrite data/trunkline.dat at every world save. */
class SnapshotGateTest {
    private static CompoundTag snapshot(long clock, String name) {
        var network = new CompoundTag();
        network.putLong("now", clock);
        network.putString("name", name);
        var out = new CompoundTag();
        out.put(NetworkData.NETWORK, network);
        out.put(NetworkData.RACKS, new CompoundTag());
        return out;
    }

    @Test
    void onlyAChangeAVeryOldClockOrTheStopIsWritten() {
        var gate = new SnapshotGate();
        var first = snapshot(100, "a");
        assertTrue(gate.worthWriting(first, false), "nothing was written yet");
        assertTrue(first.getCompound(NetworkData.NETWORK).contains("now"), "what is written keeps the clock");
        assertFalse(gate.worthWriting(snapshot(6_100, "a"), false), "only the clock moved");
        assertTrue(gate.worthWriting(snapshot(6_200, "b"), false), "something changed");
        assertFalse(gate.worthWriting(snapshot(6_300, "b"), false));
        assertTrue(gate.worthWriting(snapshot(6_200 + SnapshotGate.CLOCK_SLACK, "b"), false));
        assertTrue(gate.worthWriting(snapshot(7_000 + SnapshotGate.CLOCK_SLACK, "b"), true), "the server stops");
    }

    @Test
    void whatWasWrittenAnotherWayIsComparedWithNext() {
        var gate = new SnapshotGate();
        assertTrue(gate.worthWriting(snapshot(100, "a"), false));
        gate.wrote(snapshot(200, "granted"));
        assertFalse(gate.worthWriting(snapshot(300, "granted"), false), "the file has this already");
        assertTrue(gate.worthWriting(snapshot(400, "a"), false), "the file still says granted");
    }
}
