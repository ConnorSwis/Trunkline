package dev.trunkline.mod.cell;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which network a phone uses, from what is in range and how things went before. No server is needed: the time is
 * passed in, in ticks.
 */
final class NetworkChooser {
    /** A Wi-Fi network is moved to only after this long with a signal of {@link #MIN_SIGNAL} or more. */
    static final int STABLE_TICKS = 100;
    static final int MIN_SIGNAL = 2;
    /** Below this signal a network which wants a sign-up counts for less than any which does not. */
    static final int RESTRICTED_SIGNAL = 3;
    /** A Wi-Fi network which gives no address for this long is left, and not tried again for BLOCK_TICKS. */
    static final int ADDRESS_TICKS = 200;
    static final int BLOCK_TICKS = 1200;

    /** One network as a phone tells them apart: {@code kind} is "ap" or "tower". */
    record Id(String ssid, String kind, String owner) {
        boolean wifi() {
            return kind.equals("ap");
        }
    }

    /**
     * A network in range. {@code rank}: known Wi-Fi 0, known tower 1, other Wi-Fi 2, other tower 3. {@code usable}:
     * the phone has what it takes to get on it. {@code auto}: it may be chosen without the player asking.
     */
    record Candidate(Id id, int rank, boolean usable, boolean auto, int signal, boolean restricted) {
        Candidate(Id id, int rank, boolean usable, boolean auto, int signal) {
            this(id, rank, usable, auto, signal, false);
        }

        Candidate plan(boolean needed) {
            return new Candidate(id, rank, usable, auto, signal, needed);
        }

        /** The rank the choice goes by: weak and paid comes after everything else. */
        int standing() {
            return restricted && signal < RESTRICTED_SIGNAL ? rank + 4 : rank;
        }

        private boolean good() {
            return signal >= (restricted ? RESTRICTED_SIGNAL : MIN_SIGNAL);
        }
    }

    private Id current;
    private Id manual;
    private long addressAt;
    private final Map<Id, Long> goodSince = new HashMap<>();
    private final Map<Id, Long> blocked = new HashMap<>();
    private final Set<Id> skipped = new HashSet<>();

    Id current() {
        return current;
    }

    boolean manual() {
        return manual != null;
    }

    /** The player chose this one by hand. */
    void pick(Id id, long now) {
        manual = id;
        current = id;
        addressAt = now;
        blocked.remove(id);
        skipped.remove(id);
    }

    void automatic() {
        manual = null;
    }

    /** The player forgot it: it is left, and not chosen again while it stays in range. */
    void skip(Id id) {
        skipped.add(id);
        if (id.equals(current)) current = null;
        if (id.equals(manual)) manual = null;
    }

    /** Takes back {@link #skip}. */
    void unskip(Id id) {
        skipped.remove(id);
    }

    /**
     * The network to use from now on, or null for none. {@code served}: the one in use gives an address.
     * {@code busy}: a change now would cut something off.
     */
    Id step(long now, List<Candidate> inRange, boolean served, boolean busy) {
        var seen = new HashMap<Id, Candidate>();
        for (var candidate : inRange) seen.put(candidate.id(), candidate);
        skipped.retainAll(seen.keySet());
        blocked.values().removeIf(until -> until <= now);
        goodSince.keySet().removeIf(id -> !seen.containsKey(id) || !seen.get(id).good());
        for (var candidate : inRange) {
            if (candidate.good()) goodSince.putIfAbsent(candidate.id(), now);
        }

        if (current != null) {
            if (busy) {
                addressAt = now;
                return current;
            }
            var held = seen.get(current);
            if (held == null || !held.usable()) {
                current = null;
            } else if (served) {
                addressAt = now;
            } else if (current.wifi() && !current.equals(manual) && now - addressAt >= ADDRESS_TICKS) {
                blocked.put(current, now + BLOCK_TICKS);
                current = null;
            }
        }
        if (manual != null) {
            var wanted = seen.get(manual);
            if (wanted != null && wanted.usable()) {
                if (!manual.equals(current)) addressAt = now;
                return current = manual;
            }
            manual = null;
        }
        var held = current == null ? null : seen.get(current);
        var best = inRange.stream()
                .filter(c -> c.auto() && c.usable() && !blocked.containsKey(c.id()) && !skipped.contains(c.id()))
                // Leaving a working network for a Wi-Fi one takes a signal which has held for a while.
                .filter(c -> held == null || c.standing() < held.standing() && (!c.id().wifi()
                        || goodSince.containsKey(c.id()) && now - goodSince.get(c.id()) >= STABLE_TICKS))
                .min(Comparator.<Candidate>comparingInt(Candidate::standing)
                        .thenComparing(Comparator.comparingInt(Candidate::signal).reversed()))
                .orElse(null);
        if (best != null) {
            current = best.id();
            addressAt = now;
        }
        return current;
    }
}
