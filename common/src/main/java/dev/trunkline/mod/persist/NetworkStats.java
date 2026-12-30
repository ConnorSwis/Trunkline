package dev.trunkline.mod.persist;

import dev.trunkline.core.engine.DropReason;
import dev.trunkline.core.engine.Stats;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.rack.RackManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * The figures of the running network: a few counters kept as things happen, and gauges worked out only when
 * somebody asks. A "1m" figure is that of the last whole window of 1200 ticks. Computers are named by their id
 * only; nothing they talked to is recorded.
 *
 * <p>Owner: storage.
 */
public final class NetworkStats {
    static final int WINDOW_TICKS = 1200;
    private static final int SAMPLE_TICKS = 20;
    private static final int MAX_COMPUTERS = 1024;
    private static final int BUSIEST = 5;

    private final NetworkService network;
    /** Network events handed to each computer in the current window; computer threads add to it. */
    private final Map<Integer, LongAdder> events = new ConcurrentHashMap<>();
    private List<Map.Entry<Integer, Long>> busiest = List.of();
    private Map<DropReason, Long> dropsAtStart = new EnumMap<>(DropReason.class);
    private Map<DropReason, Long> dropsInWindow = new EnumMap<>(DropReason.class);
    private long hopsAtStart;
    private long hopsInWindow;
    private long windowStart = Long.MIN_VALUE;
    private int queuePeak;
    private int lastQueuePeak;

    public NetworkStats(NetworkService network) {
        this.network = network;
    }

    public void register() {
        Stats.shared().register("network", this::network);
        Stats.shared().register("engine", () -> network.engine().gauges());
        Stats.shared().register("devices", this::devices);
        Stats.shared().register("racks", this::racks);
        Stats.shared().register("busiest", this::busiest);
    }

    public void unregister() {
        for (var section : List.of("network", "engine", "devices", "racks", "busiest")) Stats.shared().unregister(section);
    }

    /** An event for a running computer. Any thread. */
    public void event(int computer) {
        var counter = events.get(computer);
        if (counter == null) {
            if (events.size() >= MAX_COMPUTERS) return;
            counter = events.computeIfAbsent(computer, key -> new LongAdder());
        }
        counter.increment();
    }

    /** Once a network tick, on the server thread; {@code nanos} is what the tick took. */
    public void tick(long tick, long nanos) {
        Stats.shared().time("server.network", nanos);
        Stats.shared().count("net.tick_ns_total", nanos);
        if (tick % SAMPLE_TICKS != 0 && windowStart != Long.MIN_VALUE) return;
        var metrics = network.engine().metrics();
        queuePeak = Math.max(queuePeak, metrics.inFlight());
        if (windowStart != Long.MIN_VALUE && tick - windowStart < WINDOW_TICKS) return;
        if (windowStart != Long.MIN_VALUE) {
            hopsInWindow = metrics.hops() - hopsAtStart;
            var drops = new EnumMap<DropReason, Long>(DropReason.class);
            metrics.drops().forEach((reason, total) -> {
                long since = total - dropsAtStart.getOrDefault(reason, 0L);
                if (since > 0) drops.put(reason, since);
            });
            dropsInWindow = drops;
            lastQueuePeak = queuePeak;
            var counted = new TreeMap<Integer, Long>();
            events.forEach((id, count) -> counted.put(id, count.sum()));
            busiest = counted.entrySet().stream()
                    .sorted(Map.Entry.<Integer, Long>comparingByValue(Comparator.reverseOrder()))
                    .limit(BUSIEST).map(e -> Map.entry(e.getKey(), e.getValue())).toList();
        }
        events.clear();
        windowStart = tick;
        hopsAtStart = metrics.hops();
        dropsAtStart = new EnumMap<>(DropReason.class);
        dropsAtStart.putAll(metrics.drops());
        queuePeak = metrics.inFlight();
    }

    private List<Stats.Gauge> network() {
        var engine = network.engine();
        var limits = network.config().limits;
        var metrics = engine.metrics();
        var out = new ArrayList<Stats.Gauge>();
        out.add(new Stats.Gauge("net.queue_depth", metrics.inFlight(), limits.maxInFlight, "packets"));
        out.add(new Stats.Gauge("net.queue_depth_max_1m", Math.max(lastQueuePeak, queuePeak), limits.maxInFlight,
                "packets"));
        // Saturation: what the last window used of the hops the budget allows.
        out.add(new Stats.Gauge("net.hops_1m", hopsInWindow, (long) limits.hopsPerTick * WINDOW_TICKS, "hops"));
        out.add(new Stats.Gauge("net.delivered", metrics.delivered(), 0, "packets"));
        out.add(new Stats.Gauge("net.forwarded", metrics.forwarded(), 0, "packets"));
        metrics.drops().forEach((reason, total) -> out.add(new Stats.Gauge(
                "net.drops." + reason.name().toLowerCase(Locale.ROOT), total, 0, "packets")));
        dropsInWindow.forEach((reason, count) -> out.add(new Stats.Gauge(
                "net.drops_1m." + reason.name().toLowerCase(Locale.ROOT), count, 0, "packets")));
        return out;
    }

    private List<Stats.Gauge> devices() {
        var engine = network.engine();
        int interfaces = 0;
        int running = 0;
        int blocks = 0;
        for (var kind : NodeKind.values()) {
            if (kind == NodeKind.CABLE) continue;
            var nodes = engine.nodesOfKind(kind);
            blocks += nodes.size();
            if (kind != NodeKind.NIC) continue;
            for (var node : nodes) {
                if (engine.hasRunningComputer(node.pos())) running++;
                else interfaces++;
            }
        }
        int connections = 0;
        for (int id : network.computers().keySet()) connections += engine.host(id).sockets().size();
        var out = new ArrayList<Stats.Gauge>();
        out.add(new Stats.Gauge("devices.blocks", blocks, 0, "count"));
        out.add(new Stats.Gauge("devices.active", network.computers().size(), 0, "computers"));
        out.add(new Stats.Gauge("devices.dormant", interfaces, interfaces + running, "interfaces"));
        out.add(new Stats.Gauge("devices.connections", connections, 0, "sockets"));
        out.add(new Stats.Gauge("devices.calls", engine.phones().activeCalls().size(), 0, "count"));
        return out;
    }

    private List<Stats.Gauge> racks() {
        var config = network.config().racks;
        var reasons = new TreeMap<String, Integer>();
        var racks = network.racks().list();
        for (var rack : racks) {
            if (!rack.active()) reasons.merge(rack.status(), 1, Integer::sum);
        }
        var out = new ArrayList<Stats.Gauge>();
        out.add(new Stats.Gauge("racks.active", racks.stream().filter(RackManager.Rack::active).count(),
                Math.max(0, config.maxGlobal), "count"));
        out.add(new Stats.Gauge("racks.listed", racks.size(), 0, "count"));
        reasons.forEach((reason, count) -> out.add(new Stats.Gauge(
                "racks.stopped." + reason.replaceAll("[^a-z]+", "_"), count, 0, "count")));
        return out;
    }

    private List<Stats.Gauge> busiest() {
        return busiest.stream().map(e -> new Stats.Gauge("busiest.computer_" + e.getKey(), e.getValue(), 0,
                "events/min")).toList();
    }
}
