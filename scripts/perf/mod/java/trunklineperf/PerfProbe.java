package trunklineperf;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryType;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import javax.management.NotificationEmitter;
import javax.management.openmbean.CompositeData;
import com.sun.management.GarbageCollectionNotificationInfo;
import net.minecraft.server.MinecraftServer;

/**
 * Benchmark probe, installed only on the throwaway server of scripts/perf. Reads, never changes, the game:
 * perf/ticks.csv gets the server's own tick time (the array behind {@code /tick query}) and Trunkline's queue
 * depth for every tick; perf/samples.jsonl gets CPU, heap and engine counters every 100 ticks. Creating
 * perf/gc asks for one full collection and a heap reading. Each sample also has the bytes allocated (server thread
 * and all live threads), the longest collection pause since the sample before and, where Trunkline has them, its
 * own counters ({@code /trunkline stats}), read by reflection so that the baseline without them runs too. No Trunkline or game class is linked, so the same
 * probe runs on the baseline without Trunkline. No loader class either: FabricProbe and NeoForgeProbe call
 * {@link #start} once the server has started and {@link #tick} at the end of every tick after that.
 */
public final class PerfProbe {
    private PrintWriter ticks;
    private PrintWriter samples;
    private long[] live;
    private long[] seen;
    private long count;
    private final AtomicLong longestPause = new AtomicLong();

    public void start(MinecraftServer server) {
        try {
            Files.createDirectories(Path.of("perf"));
            ticks = new PrintWriter(Files.newBufferedWriter(Path.of("perf/ticks.csv")));
            samples = new PrintWriter(Files.newBufferedWriter(Path.of("perf/samples.jsonl")));
            for (Class<?> type = server.getClass(); type != null && live == null; type = type.getSuperclass()) {
                for (Field field : type.getDeclaredFields()) {
                    if (field.getType() == long[].class && type.getName().endsWith("MinecraftServer")) {
                        field.setAccessible(true);
                        var array = (long[]) field.get(server);
                        if (array.length == 100) live = array;
                    }
                }
            }
            if (live == null) throw new IllegalStateException("tick time array not found");
            seen = live.clone();
            for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
                if (gc instanceof NotificationEmitter emitter) {
                    emitter.addNotificationListener((notification, handback) -> {
                        if (!notification.getType().equals(
                                GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION)) return;
                        var info = GarbageCollectionNotificationInfo.from((CompositeData) notification.getUserData());
                        // The concurrent cycle is not a pause; its long duration would read as one.
                        if (!info.getGcName().contains("Concurrent")) {
                            longestPause.accumulateAndGet(info.getGcInfo().getDuration(), Math::max);
                        }
                    }, null, null);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object call(Object target, Class<?> type, String name) throws ReflectiveOperationException {
        return type.getMethod(name).invoke(target);
    }

    /** Trunkline's counters, or null when Trunkline is not installed. */
    private static Object metrics() {
        try {
            var service = Class.forName("dev.trunkline.mod.net.NetworkService");
            var current = service.getMethod("current").invoke(null);
            if (current == null) return null;
            var engine = call(current, service, "engine");
            return engine == null ? null : call(engine, engine.getClass(), "metrics");
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /** Trunkline's own counters as a JSON object, or null where this build has none. */
    private static String statsCounters() {
        try {
            var type = Class.forName("dev.trunkline.core.engine.Stats");
            var snapshot = type.getMethod("snapshot").invoke(type.getMethod("shared").invoke(null));
            var counters = (Map<?, ?>) snapshot.getClass().getMethod("counters").invoke(snapshot);
            var out = new StringBuilder("{");
            for (var entry : counters.entrySet()) {
                if (out.length() > 1) out.append(',');
                // Counter keys are stable ids such as net.drops.queue_full: nothing to escape.
                out.append('"').append(entry.getKey()).append("\":").append(entry.getValue());
            }
            return out.append('}').toString();
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private static long number(Object record, String name) {
        try {
            var value = record.getClass().getMethod(name).invoke(record);
            return value instanceof Number n ? n.longValue() : 0;
        } catch (ReflectiveOperationException e) {
            return -1;
        }
    }

    public void tick(MinecraftServer server) {
        long nanos = -1;
        for (int i = 0; i < live.length; i++) {
            if (live[i] != seen[i]) nanos = live[i];
            seen[i] = live[i];
        }
        var metrics = metrics();
        long now = System.currentTimeMillis();
        // The tick time is that of the tick before this one: the server stores it after its listeners ran.
        if (nanos >= 0) ticks.println(now + "," + nanos + "," + (metrics == null ? -1 : number(metrics, "inFlight")));
        count++;
        if (Files.exists(Path.of("perf/gc"))) {
            System.gc();
            sample(now, metrics, true);
            try {
                Files.delete(Path.of("perf/gc"));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        } else if (count % 100 == 0) {
            sample(now, metrics, false);
        }
        if (count % 20 == 0) ticks.flush();
    }

    private void sample(long now, Object metrics, boolean forced) {
        var memory = ManagementFactory.getMemoryMXBean();
        long afterGc = 0;
        for (var pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP && pool.getCollectionUsage() != null) {
                afterGc += pool.getCollectionUsage().getUsed();
            }
        }
        long gcCount = 0;
        long gcMillis = 0;
        for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            gcCount += gc.getCollectionCount();
            gcMillis += gc.getCollectionTime();
        }
        var threads = ManagementFactory.getThreadMXBean();
        long computer = 0;
        long serverThread = 0;
        int computerThreads = 0;
        var names = new StringBuilder();
        for (var info : threads.getThreadInfo(threads.getAllThreadIds())) {
            if (info == null) continue;
            var name = info.getThreadName();
            long cpu = threads.getThreadCpuTime(info.getThreadId());
            if (name.equals("Server thread")) serverThread = cpu;
            if (name.startsWith("ComputerCraft")) {
                computer += cpu;
                computerThreads++;
                if (!names.isEmpty()) names.append(';');
                names.append(name);
            }
        }
        var allocating = (com.sun.management.ThreadMXBean) threads;
        long allocated = 0;
        for (long bytes : allocating.getThreadAllocatedBytes(threads.getAllThreadIds())) {
            if (bytes > 0) allocated += bytes;
        }
        var line = new StringBuilder("{\"t\":" + now + ",\"forcedGc\":" + forced
                + ",\"heapUsed\":" + memory.getHeapMemoryUsage().getUsed() + ",\"heapAfterGc\":" + afterGc
                + ",\"gcCount\":" + gcCount + ",\"gcMillis\":" + gcMillis + ",\"serverThreadCpu\":" + serverThread
                + ",\"computerCpu\":" + computer + ",\"computerThreads\":" + computerThreads
                + ",\"ccThreadNames\":\"" + names + "\""
                // The probe runs on the server thread, so the current thread is the server's.
                + ",\"serverThreadAllocated\":" + allocating.getThreadAllocatedBytes(Thread.currentThread().threadId())
                + ",\"allocated\":" + allocated + ",\"threads\":" + threads.getThreadCount() + ",\"gcMaxMillis\":" + longestPause.getAndSet(0));
        var stats = statsCounters();
        if (stats != null) line.append(",\"stats\":").append(stats);
        if (metrics != null) {
            for (var name : new String[] {"hops", "delivered", "forwarded", "inFlight"}) {
                line.append(",\"").append(name).append("\":").append(number(metrics, name));
            }
            try {
                var drops = (Map<?, ?>) metrics.getClass().getMethod("drops").invoke(metrics);
                line.append(",\"drops\":{");
                var first = true;
                for (var entry : drops.entrySet()) {
                    if (!first) line.append(',');
                    first = false;
                    line.append('"').append(entry.getKey()).append("\":").append(entry.getValue());
                }
                line.append('}');
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
        samples.println(line.append('}'));
        samples.flush();
    }
}
