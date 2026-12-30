package dev.trunkline.core.engine;

import dev.trunkline.core.graph.NodePos;
import java.util.HashMap;
import java.util.Map;

/**
 * The mode of the backbone and, when it is limited, the bytes a tick it carries between dimensions for each owner
 * and for the whole world. More terminals add nothing. Called under the engine lock.
 *
 * <p>Owner: carrier (internet contract section 7).
 */
public final class BackboneBudget {
    public enum Mode {
        /** No pairs inside one dimension; pairs between dimensions within the budgets. */
        LIMITED,
        /** Any pair, no budget. */
        UNLIMITED,
        OFF
    }

    private Mode mode = Mode.UNLIMITED;
    private long perOwner = 16384;
    private long perWorld = 65536;
    private long tick = Long.MIN_VALUE;
    private long world;
    private final Map<String, Long> owners = new HashMap<>();

    public Mode mode() {
        return mode;
    }

    public void mode(Mode mode) {
        this.mode = mode;
    }

    /** {@code network.crossBytesPerTick} and {@code network.crossWorldBytesPerTick}. */
    public void limits(long perOwnerPerTick, long perWorldPerTick) {
        perOwner = Math.max(0, perOwnerPerTick);
        perWorld = Math.max(0, perWorldPerTick);
    }

    /** Whether terminals at these two places may pair at all. */
    public boolean allows(NodePos a, NodePos b) {
        return switch (mode) {
            case UNLIMITED -> true;
            case OFF -> false;
            case LIMITED -> !a.dim().equals(b.dim());
        };
    }

    /**
     * Takes {@code bytes} from the budgets of this tick; false if there is not enough. {@code now} is the engine
     * tick. A packet larger than a whole budget still passes when nothing else has in that tick.
     */
    public boolean take(String owner, String dimPair, int bytes, long now) {
        if (mode == Mode.UNLIMITED) return true;
        if (mode == Mode.OFF) return false;
        if (now != tick) {
            tick = now;
            world = 0;
            owners.clear();
        }
        var key = owner + "|" + dimPair;
        long used = owners.getOrDefault(key, 0L);
        if (perOwner == 0 || perWorld == 0 || used > 0 && used + bytes > perOwner || world > 0 && world + bytes > perWorld) {
            return false;
        }
        owners.put(key, used + bytes);
        world += bytes;
        return true;
    }

    /** The same key whichever end is named first. */
    public static String dimPair(String a, String b) {
        return a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
    }
}
