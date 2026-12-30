package dev.trunkline.mod.cell;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * How often one holder's phones may make a noise which others hear, or buzz in silent mode. It counts per holder,
 * not per phone, so that somebody who carries several phones is no louder than somebody with one. Server thread
 * only.
 */
final class PhoneNoise {
    /** A ringtone at the holder, a short ping for a message or notice, the holder's own buzz. */
    enum Kind {
        RING(25), PING(60), BUZZ(25);

        final int gap;

        Kind(int gap) {
            this.gap = gap;
        }
    }

    private final Map<UUID, long[]> last = new HashMap<>();

    /** Whether this noise may be made at tick {@code now}; if so it is counted. */
    boolean allow(UUID holder, Kind kind, long now) {
        var times = last.computeIfAbsent(holder, id -> new long[Kind.values().length]);
        long before = times[kind.ordinal()];
        if (before != 0 && now - before < kind.gap) return false;
        times[kind.ordinal()] = now;
        return true;
    }

    /** Forgets holders whose last noise is long past. */
    void prune(long now) {
        last.values().removeIf(times -> {
            for (long time : times) {
                if (now - time < 1200) return false;
            }
            return true;
        });
    }
}
