package dev.trunkline.mod.net;

import java.util.HashMap;
import java.util.Map;

/**
 * How many grants a block may still have written to disk. Every applied grant writes the whole network file on the
 * server thread before it is answered, so a program which grants in a loop is slowed down; it is asked before
 * anything changes. Server thread only.
 */
final class GrantBudget<K> {
    static final int BURST = 32;
    static final int REFILL_TICKS = 20;

    private final int burst;
    private final int refillTicks;

    GrantBudget() {
        this(BURST, REFILL_TICKS);
    }

    GrantBudget(int burst, int refillTicks) {
        this.burst = burst;
        this.refillTicks = refillTicks;
    }

    /** The tick at which a block's budget is full again; absent: it is full. */
    private final Map<K, Long> fullAt = new HashMap<>();

    boolean room(K block, long tick) {
        return fullAt.getOrDefault(block, tick) - tick <= (long) (burst - 1) * refillTicks;
    }

    void used(K block, long tick) {
        fullAt.merge(block, tick + refillTicks, (old, fresh) -> Math.max(old, tick) + refillTicks);
    }
}
