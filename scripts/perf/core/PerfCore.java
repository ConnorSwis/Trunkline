import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.DropReason;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.host.HostStack;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Benchmarks of the pure networking core, one scenario per JVM: {@code PerfCore <scenario> [size]}. Prints one
 * JSON object. Uses only the public API of core. Every time is measured with System.nanoTime; nothing is derived
 * from a model. The engine is driven as fast as possible (ticks are not paced to 50 ms).
 */
public final class PerfCore {
    private static final Map<String, Object> OUT = new LinkedHashMap<>();
    private static final Random RANDOM = new Random(7);
    private static NetEngine engine;
    private static long tick;
    private static long events;

    public static void main(String[] args) {
        var scenario = args[0];
        int size = args.length > 1 ? Integer.parseInt(args[1]) : 100;
        OUT.put("scenario", scenario);
        OUT.put("size", size);
        long start = System.nanoTime();
        switch (scenario) {
            case "hosts" -> hosts(size);
            case "congestion" -> congestion(size);
            case "invalid" -> invalid(size);
            case "churn-grid" -> churn(size, true);
            case "churn-lines" -> churn(size, false);
            case "wireless" -> wireless(size);
            default -> throw new IllegalArgumentException(scenario);
        }
        OUT.put("wallSeconds", round((System.nanoTime() - start) / 1e9));
        System.out.println(json(OUT));
    }

    // ---- helpers ----

    private static void engine(NetLimits limits) {
        engine = new NetEngine(limits, 1234, (host, name, a) -> events++);
    }

    private static NodePos at(int x, int y, int z) {
        return new NodePos("overworld", x, y, z);
    }

    private static HostStack computer(int id, NodePos pos) {
        engine.put(NodeSpec.device(pos, NodeKind.NIC));
        engine.attachNic(id, "eth0", pos);
        var host = engine.host(id);
        host.start();
        return host;
    }

    private static void tick() {
        engine.tick(++tick);
    }

    private static long timedTick() {
        long t = System.nanoTime();
        engine.tick(++tick);
        return System.nanoTime() - t;
    }

    private static Ip4 address(HostStack host) {
        var list = host.interfaces();
        if (list.isEmpty() || list.getFirst().address() == null) return null;
        return list.getFirst().address().address();
    }

    private static Map<String, Object> stats(long[] nanos, int n) {
        var a = Arrays.copyOf(nanos, n);
        Arrays.sort(a);
        var out = new LinkedHashMap<String, Object>();
        out.put("n", n);
        if (n == 0) return out;
        out.put("avgMs", round(Arrays.stream(a).average().orElse(0) / 1e6));
        out.put("p50Ms", round(a[n / 2] / 1e6));
        out.put("p95Ms", round(a[Math.min(n - 1, (int) (n * 0.95))] / 1e6));
        out.put("p99Ms", round(a[Math.min(n - 1, (int) (n * 0.99))] / 1e6));
        out.put("maxMs", round(a[n - 1] / 1e6));
        return out;
    }

    private static double round(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    private static long heapAfterGc() {
        for (int i = 0; i < 3; i++) System.gc();
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    private static double mb(long bytes) {
        return round(bytes / 1048576.0);
    }

    private static String json(Object value) {
        if (value instanceof Map<?, ?> map) {
            var parts = new ArrayList<String>();
            map.forEach((k, v) -> parts.add("\"" + k + "\":" + json(v)));
            return "{" + String.join(",", parts) + "}";
        }
        if (value instanceof String s) return "\"" + s + "\"";
        return String.valueOf(value);
    }

    private static Map<String, Object> drops(Map<DropReason, Long> before) {
        var out = new LinkedHashMap<String, Object>();
        engine.metrics().drops().forEach((k, v) -> {
            long d = v - before.getOrDefault(k, 0L);
            if (d != 0) out.put(k.code, d);
        });
        return out;
    }

    /**
     * Segments of at most 25 computers, each a copper LAN behind its own router; every router also sits on one
     * fibre backbone. At least two segments.
     */
    private static List<HostStack> network(int count) {
        int segments = Math.max(2, (count + 24) / 25);
        int perSegment = (count + segments - 1) / segments;
        for (int z = 0; z <= (segments - 1) * 3; z++) engine.put(NodeSpec.cable(at(-1, 0, z), Medium.FIBER));
        var hosts = new ArrayList<HostStack>();
        for (int s = 0; s < segments && hosts.size() < count; s++) {
            int z = s * 3;
            engine.put(NodeSpec.device(at(0, 0, z), NodeKind.ROUTER));
            for (int i = 1; i <= perSegment && hosts.size() < count; i++) {
                engine.put(NodeSpec.cable(at(i, 0, z), Medium.COPPER));
                hosts.add(computer(hosts.size() + 1, at(i, 1, z)));
            }
        }
        OUT.put("segments", segments + 1);
        return hosts;
    }

    /** Ticks until every host has an address; records the cost of those ticks (a whole-server boot). */
    private static void boot(List<HostStack> hosts) {
        var times = new long[2000];
        int n = 0;
        long total = System.nanoTime();
        var pending = new ArrayList<>(hosts);
        while (!pending.isEmpty() && n < times.length) {
            times[n++] = timedTick();
            pending.removeIf(h -> address(h) != null);
        }
        var out = stats(times, n);
        out.put("totalSeconds", round((System.nanoTime() - total) / 1e9));
        out.put("unaddressed", pending.size());
        OUT.put("boot", out);
    }

    /** Each tick every host sends with probability {@code rate}; 80 percent leave their segment. */
    private static void traffic(String name, List<HostStack> hosts, int[] sockets, double rate, int bytes, int ticks) {
        var addresses = hosts.stream().map(PerfCore::address).toArray(Ip4[]::new);
        var tickTimes = new long[ticks];
        var total = new long[ticks];
        long sent = 0, refused = 0, received = 0, sendNanos = 0, latencySum = 0;
        int maxDepth = 0;
        long depthSum = 0;
        var latencies = new long[20_000_00];
        int samples = 0;
        var before = engine.metrics().drops();
        var payload = new byte[bytes];
        for (int t = -100; t < ticks + 100; t++) {
            boolean measured = t >= 0 && t < ticks;
            long begin = System.nanoTime();
            if (t < ticks) {
                for (int i = 0; i < hosts.size(); i++) {
                    if (RANDOM.nextDouble() >= rate) continue;
                    int to = RANDOM.nextInt(hosts.size());
                    if (to == i) to = (to + 1) % hosts.size();
                    var data = payload.clone();
                    long stamp = tick;
                    for (int b = 0; b < 8; b++) data[b] = (byte) (stamp >>> (8 * b));
                    try {
                        hosts.get(i).datagramSend(sockets[i], addresses[to], 9, data);
                        if (measured) sent++;
                    } catch (NetException e) {
                        if (measured) refused++;
                    }
                }
            }
            if (measured) sendNanos += System.nanoTime() - begin;
            long ns = timedTick();
            for (int i = 0; i < hosts.size(); i++) {
                for (var d = hosts.get(i).datagramReceive(sockets[i]); d != null; d = hosts.get(i).datagramReceive(sockets[i])) {
                    if (t < 0) continue;
                    received++;
                    long stamp = 0;
                    for (int b = 0; b < 8; b++) stamp |= (d.data()[b] & 0xFFL) << (8 * b);
                    latencySum += tick - stamp;
                    if (samples < latencies.length) latencies[samples++] = tick - stamp;
                }
            }
            if (measured) {
                tickTimes[t] = ns;
                total[t] = System.nanoTime() - begin;
                int depth = engine.metrics().inFlight();
                depthSum += depth;
                maxDepth = Math.max(maxDepth, depth);
            }
        }
        Arrays.sort(latencies, 0, samples);
        var out = new LinkedHashMap<String, Object>();
        out.put("offeredPerHostPerSecond", round(rate * 20));
        out.put("payloadBytes", bytes);
        out.put("tick", stats(tickTimes, ticks));
        out.put("tickPlusProgramCalls", stats(total, ticks));
        out.put("sent", sent);
        out.put("refused", refused);
        out.put("received", received);
        out.put("sendAvgUs", sent + refused == 0 ? 0 : round(sendNanos / 1e3 / (sent + refused)));
        if (samples > 0) {
            out.put("latencyTicksAvg", round((double) latencySum / received));
            out.put("latencyTicksP50", latencies[samples / 2]);
            out.put("latencyTicksP99", latencies[(int) (samples * 0.99)]);
            out.put("latencyTicksMax", latencies[samples - 1]);
        }
        out.put("queueDepthAvg", round((double) depthSum / ticks));
        out.put("queueDepthMax", maxDepth);
        out.put("drops", drops(before));
        OUT.put(name, out);
    }

    private static void idle(String name, int ticks) {
        var times = new long[ticks];
        for (int i = 0; i < 100; i++) tick();
        for (int i = 0; i < ticks; i++) times[i] = timedTick();
        OUT.put(name, stats(times, ticks));
    }

    private static int[] open(List<HostStack> hosts) {
        return hosts.stream().mapToInt(h -> h.datagramOpen(9).id()).toArray();
    }

    // ---- scenarios ----

    private static void hosts(int count) {
        engine(new NetLimits());
        long t = System.nanoTime();
        var hosts = network(count);
        OUT.put("buildSeconds", round((System.nanoTime() - t) / 1e9));
        boot(hosts);
        OUT.put("heapAfterBootMB", mb(heapAfterGc()));
        idle("idle", 1000);
        var sockets = open(hosts);
        traffic("light_2pps", hosts, sockets, 0.1, 256, 600);
        traffic("heavy_20pps", hosts, sockets, 1.0, 256, 600);
        streams(hosts);
        var saves = new long[30];
        for (int i = 0; i < saves.length; i++) {
            long s = System.nanoTime();
            engine.save();
            saves[i] = System.nanoTime() - s;
        }
        OUT.put("save", stats(saves, saves.length));
        OUT.put("heapAfterAllMB", mb(heapAfterGc()));
    }

    /** Half the hosts stream 256 KiB to the other half at once. */
    private static void streams(List<HostStack> hosts) {
        int pairs = Math.min(hosts.size() / 2, 100);
        var listeners = new int[pairs];
        var client = new int[pairs];
        var accepted = new int[pairs];
        var remaining = new int[pairs];
        var got = new int[pairs];
        for (int i = 0; i < pairs; i++) {
            var server = hosts.get(hosts.size() - 1 - i);
            listeners[i] = server.listen(80, 8);
            client[i] = hosts.get(i).connect(address(server), 80);
            accepted[i] = -1;
            remaining[i] = 256 * 1024;
        }
        var times = new long[4000];
        int n = 0, done = 0;
        var chunk = new byte[4096];
        var complete = new boolean[pairs];
        long bytes = 0;
        while (done < pairs && n < times.length) {
            times[n++] = timedTick();
            for (int i = 0; i < pairs; i++) {
                var server = hosts.get(hosts.size() - 1 - i);
                if (accepted[i] < 0) {
                    var a = server.accept(listeners[i]);
                    if (a != null) accepted[i] = a.id();
                }
                try {
                    if (remaining[i] > 0) remaining[i] -= hosts.get(i).send(client[i], chunk);
                } catch (NetException e) {
                    // still connecting
                }
                if (accepted[i] >= 0 && !complete[i]) {
                    for (var d = server.receive(accepted[i], 8192); d != null && d.length > 0; d = server.receive(accepted[i], 8192)) {
                        got[i] += d.length;
                        bytes += d.length;
                    }
                    if (got[i] >= 256 * 1024) {
                        complete[i] = true;
                        done++;
                    }
                }
            }
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("pairs", pairs);
        out.put("completed", done);
        out.put("ticks", n);
        out.put("payloadBytes", bytes);
        out.put("tick", stats(times, n));
        OUT.put("streams_256KiB", out);
        for (int i = 0; i < pairs; i++) {
            hosts.get(i).close(client[i]);
            hosts.get(hosts.size() - 1 - i).close(listeners[i]);
        }
    }

    /** Every host floods one sink with 8 KiB datagrams as fast as its rate limit lets it, then stops. */
    private static void congestion(int count) {
        engine(new NetLimits());
        var hosts = network(count);
        boot(hosts);
        var sockets = open(hosts);
        var sinkAddress = address(hosts.getFirst());
        var times = new long[600];
        long sent = 0, refused = 0, received = 0;
        int maxDepth = 0;
        var before = engine.metrics().drops();
        var payload = new byte[8192];
        long heapDuring = 0;
        for (int t = 0; t < times.length; t++) {
            for (int i = 1; i < hosts.size(); i++) {
                for (int k = 0; k < 4; k++) {
                    try {
                        hosts.get(i).datagramSend(sockets[i], sinkAddress, 9, payload);
                        sent++;
                    } catch (NetException e) {
                        refused++;
                    }
                }
            }
            times[t] = timedTick();
            while (hosts.getFirst().datagramReceive(sockets[0]) != null) received++;
            maxDepth = Math.max(maxDepth, engine.metrics().inFlight());
            if (t == 500) heapDuring = heapAfterGc();
        }
        int drain = 0;
        while (engine.metrics().inFlight() > 0 && drain < 10_000) {
            tick();
            drain++;
            while (hosts.getFirst().datagramReceive(sockets[0]) != null) received++;
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("tick", stats(times, times.length));
        out.put("sent", sent);
        out.put("refused", refused);
        out.put("received", received);
        out.put("queueDepthMax", maxDepth);
        out.put("drainTicks", drain);
        out.put("drops", drops(before));
        out.put("heapDuringMB", mb(heapDuring));
        out.put("heapAfterDrainMB", mb(heapAfterGc()));
        OUT.put("flood", out);
    }

    /** Every host, every tick, does one of the things that cannot work. */
    private static void invalid(int count) {
        engine(new NetLimits());
        var hosts = network(count);
        boot(hosts);
        var sockets = open(hosts);
        var names = new String[] {"unknownOnLink", "unknownRemote", "noRoute", "closedPort", "ttl1Ping",
            "broadcast", "oversize", "badSocket"};
        var times = new long[names.length][600];
        var nanos = new long[names.length];
        var calls = new long[names.length];
        var tickTimes = new long[600];
        var before = engine.metrics().drops();
        var small = new byte[64];
        var big = new byte[9000];
        var addresses = hosts.stream().map(PerfCore::address).toArray(Ip4[]::new);
        for (int t = 0; t < tickTimes.length; t++) {
            for (int i = 0; i < hosts.size(); i++) {
                int kind = (t + i) % names.length;
                var host = hosts.get(i);
                long s = System.nanoTime();
                try {
                    switch (kind) {
                        case 0 -> host.datagramSend(sockets[i], new Ip4((addresses[i].value() & ~0xFF) | 250), 9, small);
                        case 1 -> host.datagramSend(sockets[i], new Ip4((addresses[(i + 30) % hosts.size()].value() & ~0xFF) | 250), 9, small);
                        case 2 -> host.datagramSend(sockets[i], Ip4.parse("172.30.1.1"), 9, small);
                        case 3 -> host.datagramSend(sockets[i], addresses[(i + 30) % hosts.size()], 7, small);
                        case 4 -> host.ping(addresses[(i + 30) % hosts.size()], 1);
                        case 5 -> host.datagramSend(sockets[i], Ip4.BROADCAST, 9, small);
                        case 6 -> host.datagramSend(sockets[i], addresses[(i + 1) % hosts.size()], 9, big);
                        default -> host.datagramSend(99_999, addresses[i], 9, small);
                    }
                } catch (NetException e) {
                    // expected
                }
                nanos[kind] += System.nanoTime() - s;
                calls[kind]++;
            }
            tickTimes[t] = timedTick();
            for (int i = 0; i < hosts.size(); i++) while (hosts.get(i).datagramReceive(sockets[i]) != null) { }
        }
        var out = new LinkedHashMap<String, Object>();
        for (int k = 0; k < names.length; k++) out.put(names[k] + "CallAvgUs", round(nanos[k] / 1e3 / calls[k]));
        out.put("tick", stats(tickTimes, tickTimes.length));
        out.put("drops", drops(before));
        out.put("heapAfterMB", mb(heapAfterGc()));
        OUT.put("invalid", out);
    }

    /**
     * A graph of {@code cables} fibre cables with 2 routers and 100 computers. {@code grid}: one connected
     * square sheet with the devices standing on it. Otherwise separate lines of 250 cables, the devices on the
     * first ones. Then single cables are broken and replaced, one change per tick.
     */
    private static void churn(int cables, boolean grid) {
        engine(new NetLimits());
        long emptyHeap = heapAfterGc();
        int side = (int) Math.ceil(Math.sqrt(cables));
        var positions = new ArrayList<NodePos>(cables);
        for (int i = 0; i < cables; i++) {
            positions.add(grid ? at(i % side, 0, i / side) : at(i % 250, 0, (i / 250) * 3));
        }
        long t = System.nanoTime();
        for (var p : positions) engine.put(NodeSpec.cable(p, Medium.FIBER));
        OUT.put("putSeconds", round((System.nanoTime() - t) / 1e9));
        int devices = 100;
        var hosts = new ArrayList<HostStack>();
        // Devices sit on top of the cables, spaced two apart so that they do not touch each other.
        for (int i = 0; i < devices + 2; i++) {
            NodePos below;
            if (grid) {
                int perRow = Math.max(1, side / 2);
                below = at((i % perRow) * 2, 0, (i / perRow) * 2);
            } else {
                int lines = cables / 250;
                int perLine = (devices + 2 + lines - 1) / lines;
                below = at((i % perLine) * 2, 0, (i / perLine) * 3);
            }
            var above = new NodePos(below.dim(), below.x(), 1, below.z());
            if (i < 2) engine.put(NodeSpec.device(above, NodeKind.ROUTER));
            else hosts.add(computer(i, above));
        }
        t = System.nanoTime();
        tick();
        OUT.put("firstBuildMs", round((System.nanoTime() - t) / 1e6));
        var bootTimes = new long[200];
        for (int i = 0; i < bootTimes.length; i++) bootTimes[i] = timedTick();
        OUT.put("first200Ticks", stats(bootTimes, bootTimes.length));
        OUT.put("addressed", hosts.stream().filter(h -> address(h) != null).count());
        OUT.put("heapGraphMB", mb(heapAfterGc() - emptyHeap));
        idle("idle", 200);
        int changes = cables >= 100_000 && grid ? 20 : cables >= 10_000 ? 60 : 200;
        var times = new long[changes];
        for (int i = 0; i < changes; i++) {
            var p = positions.get(cables / 2 + (i / 2) * 3 + 1);
            if (i % 2 == 0) engine.remove(p);
            else engine.put(NodeSpec.cable(p, Medium.FIBER));
            times[i] = timedTick();
        }
        OUT.put("tickAfterOneCableChange", stats(times, changes));
        var saves = new long[10];
        for (int i = 0; i < saves.length; i++) {
            long s = System.nanoTime();
            engine.save();
            saves[i] = System.nanoTime() - s;
        }
        OUT.put("save", stats(saves, saves.length));
    }

    /** Wireless computers walking past a row of access points; each changes position every tick. */
    private static void wireless(int count) {
        engine(new NetLimits());
        int bases = 40;
        engine.put(NodeSpec.device(at(-1, 0, 0), NodeKind.ROUTER));
        for (int x = 0; x <= (bases - 1) * 30; x++) engine.put(NodeSpec.cable(at(x, 0, 0), Medium.FIBER));
        for (int b = 0; b < bases; b++) engine.put(NodeSpec.device(at(b * 30, 1, 0), NodeKind.ACCESS_POINT));
        var hosts = new ArrayList<HostStack>();
        var where = new int[count];
        for (int i = 0; i < count; i++) {
            where[i] = RANDOM.nextInt((bases - 1) * 30);
            engine.attachWireless(i + 1, "wlan0", engine.newDeviceId(), at(where[i], 2, 3));
            var h = engine.host(i + 1);
            h.start();
            hosts.add(h);
        }
        boot(hosts);
        idle("idle", 600);
        var move = new long[600];
        var ticks = new long[600];
        for (int t = 0; t < 600; t++) {
            long s = System.nanoTime();
            for (int i = 0; i < count; i++) {
                where[i] = (where[i] + 1) % ((bases - 1) * 30);
                engine.moveWireless(i + 1, "wlan0", at(where[i], 2, 3));
                // A program looks at its interface now and then, which makes the engine refresh at once.
                if ((i + t) % 20 == 0) hosts.get(i).interfaces();
            }
            move[t] = System.nanoTime() - s;
            ticks[t] = timedTick();
        }
        OUT.put("movePhase", stats(move, move.length));
        OUT.put("tickWhileMoving", stats(ticks, ticks.length));
    }
}
