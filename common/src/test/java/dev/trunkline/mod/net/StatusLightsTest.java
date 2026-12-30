package dev.trunkline.mod.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.graph.NodePos;
import java.util.HashSet;
import org.junit.jupiter.api.Test;

/** A light which changes makes clients rebuild its chunk section: one room must not do so many times a second. */
class StatusLightsTest {
    @Test
    void aWholeChunkColumnIsLookedAtInOneTick() {
        var slots = new HashSet<Integer>();
        for (int x = -32; x < -16; x++) {
            for (int y = -64; y < 320; y += 7) {
                for (int z = 48; z < 64; z++) {
                    slots.add(StatusLights.slotOf(new NodePos("minecraft:overworld", x, y, z)));
                }
            }
        }
        assertEquals(1, slots.size());
    }

    @Test
    void columnsAreStillSpreadOverThePeriod() {
        var slots = new HashSet<Integer>();
        for (int x = 0; x < 8; x++) {
            for (int z = 0; z < 8; z++) {
                slots.add(StatusLights.slotOf(new NodePos("minecraft:overworld", x * 16, 64, z * 16)));
            }
        }
        assertTrue(slots.size() > StatusLights.PERIOD * 3 / 4, slots.toString());
    }
}
