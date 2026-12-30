package dev.trunkline.mod;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Runs one part of a tick so that its failure stops nothing else; each part is logged at most once a minute. */
public final class Faults {
    private static final long QUIET_MILLIS = 60_000;
    private static final Map<String, Long> LOGGED = new ConcurrentHashMap<>();

    private Faults() {
    }

    /** False if the part failed. */
    public static boolean run(String part, Runnable work) {
        try {
            work.run();
            return true;
        } catch (RuntimeException e) {
            failed(part, e);
            return false;
        }
    }

    /** Logs the failure of a part, at most once a minute. */
    public static void failed(String part, RuntimeException e) {
        long now = System.currentTimeMillis();
        var last = LOGGED.get(part);
        if (last == null || now - last >= QUIET_MILLIS) {
            if (LOGGED.size() > 256) LOGGED.clear();
            LOGGED.put(part, now);
            TrunklineMod.LOG.error("Trunkline: {} failed", part, e);
        }
    }
}
