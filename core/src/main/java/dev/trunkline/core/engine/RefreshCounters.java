package dev.trunkline.core.engine;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/** What refreshing the derived state costs and who asks for it. Engine lock held. */
final class RefreshCounters {
    /** The parts of a refresh, in the order they run. */
    enum Phase {
        TOPOLOGY, ASSOCIATION, OWNERSHIP, INDEX, LEASES, APPROVALS, ROUTES, LINKS
    }

    long nanos;
    long maxNanos;
    long mostInTick;
    long mostNanosInTick;
    private long inTick;
    private long nanosInTick;
    private long started;
    private long last;
    private final long[] phases = new long[Phase.values().length];
    private final Map<String, Long> callers = new TreeMap<>();
    private final long[] reasons = new long[Derived.Reason.values().length];

    void invalidated(Derived.Reason reason) {
        reasons[reason.ordinal()]++;
    }

    Map<String, Long> reasons() {
        var out = new LinkedHashMap<String, Long>();
        for (var reason : Derived.Reason.values()) {
            out.put(reason.name().toLowerCase(java.util.Locale.ROOT), reasons[reason.ordinal()]);
        }
        return out;
    }

    /** A refresh which began at {@code at}, in {@link System#nanoTime}, turned out to have work to do. */
    void begin(long at) {
        started = at;
        last = at;
        mostInTick = Math.max(mostInTick, ++inTick);
        callers.merge(caller(), 1L, Long::sum);
    }

    /** The part of the refresh which just ended. */
    void phase(Phase phase) {
        long now = System.nanoTime();
        phases[phase.ordinal()] += now - last;
        last = now;
    }

    void end() {
        long took = last - started;
        nanos += took;
        maxNanos = Math.max(maxNanos, took);
        mostNanosInTick = Math.max(mostNanosInTick, nanosInTick += took);
    }

    void tick() {
        inTick = 0;
        nanosInTick = 0;
    }

    Map<String, Long> phases() {
        var out = new LinkedHashMap<String, Long>();
        for (var phase : Phase.values()) out.put(phase.name().toLowerCase(java.util.Locale.ROOT), phases[phase.ordinal()]);
        return out;
    }

    Map<String, Long> callers() {
        return new TreeMap<>(callers);
    }

    /** The first frame outside the refreshing itself, as "Class.method". Only walked when there is work. */
    private static String caller() {
        return StackWalker.getInstance().walk(frames -> frames
                .filter(f -> !f.getMethodName().equals("refresh") && !f.getMethodName().equals("begin")
                        && !f.getMethodName().equals("caller"))
                .findFirst()
                .map(f -> {
                    var type = f.getClassName();
                    var method = f.getMethodName();
                    // A lambda is named after the method it stands in.
                    if (method.startsWith("lambda$")) method = method.split("\\$")[1];
                    return type.substring(type.lastIndexOf('.') + 1) + "." + method;
                })
                .orElse("unknown"));
    }
}
