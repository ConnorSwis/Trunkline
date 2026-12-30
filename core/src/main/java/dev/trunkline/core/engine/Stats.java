package dev.trunkline.core.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Cheap counters, timings and gauges of the running server, shown by {@code /trunkline stats} and read by the
 * measuring probes. Fixed memory, safe from any thread. Never holds a name, address or content anybody visited.
 *
 * <p>Owner: storage (internet contract section 6). Everybody else only counts and registers gauges.
 */
public final class Stats {
    /** Counter names kept at most; a new one beyond this is ignored. */
    public static final int MAX_COUNTERS = 512;
    /** Timed parts kept at most. */
    public static final int MAX_PARTS = 64;
    /** Runs of a part from which the average, 99th percentile and maximum are taken. */
    public static final int SAMPLES = 1200;

    /** One store or queue: how full it is. {@code unit} is "count", "bytes", "files" and the like. */
    public record Gauge(String id, long value, long capacity, String unit) {
    }

    /** The gauges of one area, under its name. */
    public record Section(String name, List<Gauge> gauges) {
    }

    /**
     * Time spent in one part: {@code count} runs since the start of the period, and the average, 99th percentile
     * and maximum of the last {@link #SAMPLES} of them.
     */
    public record Timing(String part, long count, long avgNanos, long p99Nanos, long maxNanos) {
    }

    /** {@code periodMillis} is how long the counters and timings cover. */
    public record Snapshot(Map<String, Long> counters, List<Timing> timings, List<Section> sections,
            long periodMillis) {
        public static final Snapshot EMPTY = new Snapshot(Map.of(), List.of(), List.of(), 0);
    }

    private static final class Ring {
        private final long[] samples = new long[SAMPLES];
        private int next;
        private int size;
        private long count;

        synchronized void add(long nanos) {
            samples[next] = nanos;
            next = (next + 1) % SAMPLES;
            if (size < SAMPLES) size++;
            count++;
        }

        synchronized Timing timing(String part) {
            var sorted = Arrays.copyOf(samples, size);
            Arrays.sort(sorted);
            long sum = 0;
            for (long sample : sorted) sum += sample;
            int p99 = Math.max(0, (int) Math.ceil(size * 0.99) - 1);
            return size == 0 ? new Timing(part, count, 0, 0, 0)
                    : new Timing(part, count, sum / size, sorted[p99], sorted[size - 1]);
        }
    }

    /** The four counters of one payload, so that counting a packet builds no string. */
    private record Payload(LongAdder packets, LongAdder bytes) {
    }

    private static final Stats SHARED = new Stats();

    public static Stats shared() {
        return SHARED;
    }

    private final Map<String, LongAdder> counters = new ConcurrentHashMap<>();
    private final Map<String, Ring> parts = new ConcurrentHashMap<>();
    private final Map<String, Payload> toClient = new ConcurrentHashMap<>();
    private final Map<String, Payload> toServer = new ConcurrentHashMap<>();
    private final Map<String, Supplier<List<Gauge>>> sections = new ConcurrentSkipListMap<>();
    private final LongSupplier clock;
    private volatile long since;
    private volatile boolean timed = true;

    public Stats() {
        this(System::currentTimeMillis);
    }

    /** With a clock of its own, for tests. */
    public Stats(LongSupplier clock) {
        this.clock = clock;
        this.since = clock.getAsLong();
    }

    private LongAdder counter(String name) {
        var found = counters.get(name);
        if (found != null) return found;
        return counters.size() >= MAX_COUNTERS ? null : counters.computeIfAbsent(name, key -> new LongAdder());
    }

    /** Adds to a counter. {@code counter} is a stable key such as {@code net.drops.queue_full}. */
    public void count(String counter, long n) {
        var found = counter(counter);
        if (found != null) found.add(n);
    }

    /** Whether {@link #time} keeps anything ({@code stats.enabled}); counters are always kept. */
    public void timings(boolean on) {
        timed = on;
        if (!on) parts.clear();
    }

    /** One timed run of a part, such as {@code net.tick}. */
    public void time(String part, long nanos) {
        if (!timed) return;
        var ring = parts.get(part);
        if (ring == null) {
            if (parts.size() >= MAX_PARTS) return;
            ring = parts.computeIfAbsent(part, key -> new Ring());
        }
        ring.add(nanos);
    }

    /**
     * A payload really sent or received: counts {@code s2c.<id>.packets|bytes} or {@code c2s.<id>.packets|bytes}.
     */
    public void payload(String id, boolean toClient, int bytes) {
        var map = toClient ? this.toClient : this.toServer;
        var found = map.get(id);
        if (found == null) {
            if (map.size() >= MAX_COUNTERS) return;
            found = map.computeIfAbsent(id, key -> new Payload(new LongAdder(), new LongAdder()));
        }
        found.packets().increment();
        found.bytes().add(bytes);
    }

    /** Everything as it is now. Gauges are asked here, so call it on the server thread. */
    public Snapshot snapshot() {
        var all = new TreeMap<String, Long>();
        counters.forEach((name, value) -> all.put(name, value.sum()));
        payloads(all, "s2c.", toClient);
        payloads(all, "c2s.", toServer);
        var timings = new ArrayList<Timing>();
        new TreeMap<>(parts).forEach((part, ring) -> timings.add(ring.timing(part)));
        var out = new ArrayList<Section>();
        sections.forEach((name, gauges) -> {
            try {
                out.add(new Section(name, List.copyOf(gauges.get())));
            } catch (RuntimeException e) {
                System.getLogger("trunkline").log(System.Logger.Level.WARNING,
                        "The figures of " + name + " could not be read", e);
            }
        });
        return new Snapshot(new LinkedHashMap<>(all), timings, out, Math.max(0, clock.getAsLong() - since));
    }

    private static void payloads(Map<String, Long> into, String prefix, Map<String, Payload> map) {
        map.forEach((id, payload) -> {
            into.put(prefix + id + ".packets", payload.packets().sum());
            into.put(prefix + id + ".bytes", payload.bytes().sum());
        });
    }

    /** The gauges of an area; a second registration of a name replaces the first. Asked only for a snapshot. */
    public void register(String section, Supplier<List<Gauge>> gauges) {
        sections.put(section, gauges);
    }

    public void unregister(String section) {
        sections.remove(section);
    }

    /** Clears counters and timings ({@code /trunkline stats reset}); registrations stay. */
    public void reset() {
        counters.clear();
        parts.clear();
        toClient.clear();
        toServer.clear();
        since = clock.getAsLong();
    }
}
