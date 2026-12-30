package dev.trunkline.core.capacity;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared capacity of links, radios, backbones and routers, as virtual queues in microseconds. A packet waits for
 * what is queued ahead of it, not for its own transmission time, so an idle resource never delays it. At most
 * {@link #BACKLOG_US} is queued on a resource, and each active flow may hold only its share of that. Nothing is
 * saved. Called under the engine lock.
 */
public final class LinkCapacity {
    public static final long BACKLOG_US = 400_000;
    private static final int MAX_RESOURCES = 16_384;
    private static final int MAX_FLOWS = 256;
    private static final int WINDOW = 5;

    private static final class Resource {
        long freeAt;
        long limit;
        /** Flow to the time its own share of the queue is used up. */
        final Map<String, Long> flows = new HashMap<>();
        final long[] second = new long[WINDOW];
        final long[] bytes = new long[WINDOW];
        final long[] drops = new long[WINDOW];

        int slot(long now) {
            long s = Math.floorDiv(now, 1_000_000L) + 1;
            int i = (int) Math.floorMod(s, (long) WINDOW);
            if (second[i] != s) {
                second[i] = s;
                bytes[i] = 0;
                drops[i] = 0;
            }
            return i;
        }
    }

    private final LinkedHashMap<LinkKey, Resource> resources = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<LinkKey, Resource> eldest) {
            return size() > MAX_RESOURCES;
        }
    };
    private long latestUs;

    /**
     * Queues a packet of {@code size} bytes on every resource of the path, or on none. Returns the time it leaves,
     * or -1 if a queue is full. A limit of 0 or less does not limit that resource.
     */
    public long reserve(List<LinkKey> path, long[] bytesPerSecond, String flow, int size, long startUs) {
        if (path.size() != bytesPerSecond.length) throw new IllegalArgumentException("one rate for each resource");
        latestUs = Math.max(latestUs, startUs);
        int count = path.size();
        var hops = new Resource[count];
        var mine = new long[count];
        var ahead = new long[count];
        long leave = startUs;
        for (int i = 0; i < count; i++) {
            long rate = bytesPerSecond[i];
            if (rate <= 0) continue;
            var r = resources.computeIfAbsent(path.get(i), k -> new Resource());
            r.limit = rate;
            long tx = Math.max(1, Math.max(0, size) * 1_000_000L / rate);
            r.flows.values().removeIf(until -> until <= startUs);
            long held = r.flows.getOrDefault(flow, startUs) - startUs;
            int active = r.flows.size() + (r.flows.containsKey(flow) ? 0 : 1);
            long backlog = Math.max(0, r.freeAt - startUs);
            // A flow with nothing queued always gets one packet in, unless the queue is at twice its length.
            boolean full = held > 0 && (held + tx * active > BACKLOG_US || backlog > BACKLOG_US)
                    || backlog > 2 * BACKLOG_US || !r.flows.containsKey(flow) && r.flows.size() >= MAX_FLOWS;
            if (full) {
                r.drops[r.slot(startUs)]++;
                return -1;
            }
            hops[i] = r;
            mine[i] = startUs + held + tx * active;
            ahead[i] = tx;
            leave = Math.max(leave, r.freeAt);
        }
        long t = startUs;
        for (int i = 0; i < count; i++) {
            var r = hops[i];
            if (r == null) continue;
            t = Math.max(t, r.freeAt);
            r.freeAt = t + ahead[i];
            r.flows.put(flow, mine[i]);
            r.bytes[r.slot(startUs)] += Math.max(0, size);
        }
        return leave;
    }

    /** Moves the clock of the samples on while nothing is sent. */
    public void advance(long nowUs) {
        latestUs = Math.max(latestUs, nowUs);
    }

    public Sample sample(LinkKey key) {
        var r = resources.get(key);
        return r == null ? new Sample(0, 0, 0, 0) : sample(r);
    }

    private Sample sample(Resource r) {
        long current = Math.floorDiv(latestUs, 1_000_000L) + 1;
        long bytes = 0;
        long drops = 0;
        for (int i = 0; i < WINDOW; i++) {
            if (r.second[i] > current - WINDOW) {
                bytes += r.bytes[i];
                drops += r.drops[i];
            }
        }
        return new Sample(bytes / WINDOW, r.limit, Math.max(0, r.freeAt - latestUs), drops);
    }

    /** The resources that carried, refused or still hold something. */
    public Map<LinkKey, Sample> busy() {
        var out = new LinkedHashMap<LinkKey, Sample>();
        // Iteration does not change the access order.
        for (var entry : resources.entrySet()) {
            var s = sample(entry.getValue());
            if (s.bytesPerSecond() > 0 || s.queueUs() > 0 || s.drops() > 0) out.put(entry.getKey(), s);
        }
        return out;
    }

    public void clear() {
        resources.clear();
    }
}
