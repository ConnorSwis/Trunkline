package dev.trunkline.core.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Bounded rolling counters of links: sixty one-minute buckets for each subject, filled only when something
 * happens, kept in memory and never written. When there are more subjects than allowed, the one quiet longest is
 * forgotten. Called under the engine lock.
 *
 * <p>A subject is congested when more than 20 packets, and more than one in twenty, were dropped for its queue or
 * rate in one minute. That is raised once, and CLEAR when traffic flows again after a minute without it.
 *
 * <p>Owner: carrier (internet contract section 7). The engine feeds it; {@code router.Transit} and
 * {@code BaseAccess} count their own agreements and leases.
 */
public final class LinkStats {
    public enum Kind {
        PORT, TRANSIT, BASE, LEASE, BACKBONE
    }

    /**
     * One subject. {@code id} is a router's device id (PORT, TRANSIT), a base's position (BASE, LEASE) or a
     * terminal's position (BACKBONE); {@code peer} is the port number, the buyer's device id, the carrier domain,
     * the partner's position, or "".
     */
    public record Key(Kind kind, String id, String peer) {
    }

    /** One minute; {@code at} is its start in UTC epoch milliseconds, sizes in bytes. */
    public record Minute(long at, long up, long down, long packets, long queueDrops, long serviceDrops, long rateDrops,
            long lossDrops, long otherDrops) {
    }

    /** The link came up or went down. */
    public record Change(long at, boolean up) {
    }

    public enum AlertKind {
        DOWN, UP, CONGESTED, CLEAR, EXHAUSTED, EXPIRED
    }

    /** Raised only when something changes, at most one for a subject and kind in a minute. */
    public record Alert(Key subject, AlertKind kind, long at) {
    }

    public static final int MINUTES = 60;
    public static final int CHANGES = 16;

    private static final long MINUTE = 60_000;
    private static final int CONGESTED_DROPS = 20;
    private static final int MAX_OBSERVERS = 1024;
    private static final int UP = 0, DOWN = 1, PACKETS = 2, QUEUE = 3, PLAN = 4, RATE = 5, LOSS = 6, OTHER = 7;

    private static final class Subject {
        final long since;
        /** One row for each minute of the hour; {@code minute} says which it holds. */
        final long[] minute = new long[MINUTES];
        final long[][] counts = new long[MINUTES][];
        final ArrayDeque<Change> changes = new ArrayDeque<>();
        Boolean up;
        boolean congested;
        long congestedMinute;
        /** The minute each kind of alert was last raised in, plus one. */
        final long[] raised = new long[AlertKind.values().length];

        Subject(long now) {
            since = now;
        }
    }

    private final LongSupplier clock;
    /** In the order of last use, so that the one quiet longest is found without a search. */
    private final Map<Key, Subject> subjects = new LinkedHashMap<>(16, 0.75f, true);
    private final List<Consumer<Alert>> observers = new ArrayList<>();
    private int max = 512;

    public LinkStats(LongSupplier clock) {
        this.clock = clock;
    }

    /** {@code network.statsSubjects}. */
    public void maxSubjects(int subjects) {
        max = Math.max(0, subjects);
    }

    /** Null when nothing may be counted. */
    private Subject subject(Key key, long now) {
        var subject = subjects.get(key);
        if (subject == null) {
            if (max == 0) return null;
            while (subjects.size() >= max) {
                var quietest = subjects.keySet().iterator();
                quietest.next();
                quietest.remove();
            }
            subject = new Subject(now);
            subjects.put(key, subject);
        }
        return subject;
    }

    private static long[] row(Subject subject, long minute) {
        int slot = (int) Math.floorMod(minute, MINUTES);
        if (subject.counts[slot] == null || subject.minute[slot] != minute) {
            subject.minute[slot] = minute;
            subject.counts[slot] = new long[8];
        }
        return subject.counts[slot];
    }

    public void traffic(Key key, long up, long down) {
        long now = clock.getAsLong();
        var subject = subject(key, now);
        if (subject == null) return;
        long minute = now / MINUTE;
        var row = row(subject, minute);
        row[UP] += up;
        row[DOWN] += down;
        row[PACKETS]++;
        if (subject.congested && minute > subject.congestedMinute + 1) {
            subject.congested = false;
            raise(subject, key, AlertKind.CLEAR, now);
        }
    }

    public void drop(Key key, DropReason reason) {
        long now = clock.getAsLong();
        var subject = subject(key, now);
        if (subject == null) return;
        long minute = now / MINUTE;
        var row = row(subject, minute);
        row[switch (reason) {
            case QUEUE_FULL -> QUEUE;
            case TRANSIT, SUSPENDED, CARRIER, RESTRICTED -> PLAN;
            case RATE_LIMITED -> RATE;
            case LOSS, PARTITIONED -> LOSS;
            default -> OTHER;
        }]++;
        long crowded = row[QUEUE] + row[RATE];
        if (crowded > CONGESTED_DROPS && crowded * 20 > row[PACKETS] + crowded) {
            subject.congestedMinute = minute;
            if (!subject.congested) {
                subject.congested = true;
                raise(subject, key, AlertKind.CONGESTED, now);
            }
        }
    }

    public void state(Key key, boolean up) {
        long now = clock.getAsLong();
        var subject = subject(key, now);
        if (subject == null || subject.up != null && subject.up == up) return;
        boolean known = subject.up != null;
        subject.up = up;
        subject.changes.add(new Change(now, up));
        while (subject.changes.size() > CHANGES) subject.changes.removeFirst();
        // The first thing learnt about a link is news only if it is bad.
        if (known || !up) raise(subject, key, up ? AlertKind.UP : AlertKind.DOWN, now);
    }

    /** A plan or agreement ran out or ended; only reported to observers. */
    public void alert(Key key, AlertKind kind) {
        long now = clock.getAsLong();
        var subject = subject(key, now);
        if (subject != null) raise(subject, key, kind, now);
    }

    private void raise(Subject subject, Key key, AlertKind kind, long now) {
        long stamp = now / MINUTE + 1;
        if (subject.raised[kind.ordinal()] == stamp) return;
        subject.raised[kind.ordinal()] = stamp;
        var alert = new Alert(key, kind, now);
        for (var observer : List.copyOf(observers)) observer.accept(alert);
    }

    /** The last {@code minutes} (at most {@link #MINUTES}), oldest first; quiet minutes may be missing. */
    public List<Minute> minutes(Key key, int minutes) {
        var subject = subjects.get(key);
        var out = new ArrayList<Minute>();
        if (subject == null) return out;
        long now = clock.getAsLong() / MINUTE;
        for (long minute = now - Math.clamp(minutes, 0, MINUTES) + 1; minute <= now; minute++) {
            int slot = (int) Math.floorMod(minute, MINUTES);
            var row = subject.counts[slot];
            if (row == null || subject.minute[slot] != minute) continue;
            out.add(new Minute(minute * MINUTE, row[UP], row[DOWN], row[PACKETS], row[QUEUE], row[PLAN], row[RATE],
                    row[LOSS], row[OTHER]));
        }
        return out;
    }

    public List<Change> changes(Key key) {
        var subject = subjects.get(key);
        return subject == null ? List.of() : List.copyOf(subject.changes);
    }

    /** Since when the subject has been counted, or 0 if it is not. */
    public long since(Key key) {
        var subject = subjects.get(key);
        return subject == null ? 0 : subject.since;
    }

    /**
     * Calls {@code observer} for every alert, under the engine lock: it may only queue something and return.
     * Closing the result stops it.
     */
    public AutoCloseable observe(Consumer<Alert> observer) {
        if (observers.size() >= MAX_OBSERVERS) throw new NetException("limit", "too many monitors");
        observers.add(observer);
        return () -> observers.remove(observer);
    }
}
