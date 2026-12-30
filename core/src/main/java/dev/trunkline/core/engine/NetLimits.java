package dev.trunkline.core.engine;

import dev.trunkline.core.graph.TopologyLimits;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Every hard limit. Fields may be changed (server configuration) before the engine is constructed.
 * Times are in ticks (50 ms).
 */
public final class NetLimits {
    public int copperRun = 64;
    public int fiberRun = 1024;
    public boolean backboneEnabled = true;
    public int apRange = 24;
    public int towerRange = 128;
    public int mastRange = 64;
    public int maxMasts = 16;

    public int copperBytesPerTick = 32 * 1024;
    public int fiberBytesPerTick = 256 * 1024;
    public int radioBytesPerTick = 16 * 1024;
    public int portBurstBytes = 64 * 1024;
    public int portQueuePackets = 128;
    public int hopsPerTick = 4000;
    public int maxInFlight = 16384;
    public int maxInFlightPerHost = 1024;
    public int ttl = 32;
    public int hostPacketsPerTick = 40;
    public int hostPacketBurst = 80;
    public int broadcastPerSecond = 5;
    public int broadcastBurst = 20;
    public int icmpErrorsPerTick = 64;

    public int maxDatagram = 8192;
    public int maxSockets = 64;
    public int datagramQueue = 64;
    public int datagramQueueBytes = 128 * 1024;
    public int defaultBacklog = 32;
    public int maxBacklog = 64;
    public int mss = 4096;
    public int window = 32 * 1024;
    public int rtoTicks = 20;
    public int rtoMinTicks = 10;
    public int rtoMaxTicks = 160;
    public int retries = 6;
    public int synRetries = 3;
    public int connectTimeoutTicks = 200;
    public int keepaliveTicks = 1200;
    public int lingerTicks = 600;
    public int timeWaitTicks = 200;
    public int maxSecurePerHost = 64;
    public int maxSecure = 1024;
    public int secureHandshakeTicks = 200;

    public int pingTimeoutTicks = 100;
    public int traceTimeoutTicks = 40;
    public int maxProbes = 16;

    public int maxHostRoutes = 16;
    public int maxInterfaces = 8;
    public int dhcpLeaseTicks = 72_000;
    public int dhcpOfferTicks = 200;
    public int maxLeases = 240;
    public int maxPasswordAttemptsPerMinute = 5;
    public int maxKeyAttemptsPerMinute = 5;
    /** Changes of interface settings (configure, join, leave) a computer may make at once. */
    public int settingsBurst = 256;
    /** Ticks in which one more change of settings is allowed again. */
    public int settingsRefillTicks = 10;

    /** Milliseconds a tick the engine may spend delivering before it leaves the rest for later. */
    public int netMillisPerTick = 4;
    /** Cable additions wait this many quiet ticks before the network is worked out again. */
    public int topologyDebounceTicks = 4;
    /** But never longer than this. */
    public int topologyMaxDelayTicks = 20;
    /** Saved interface settings of wireless devices and unused provisions; least recently used go first. */
    public int maxSavedInterfaces = 4096;

    /**
     * Whether cables, radios, backbones and routers have a shared capacity which competing transfers split. The
     * mod turns it on; a plain engine has only the per-sender limits.
     */
    public boolean sharedCapacity = false;
    /** Shared airtime of one access point or tower, bytes a second. */
    public int radioSharedBytes = 32 * 1024;
    /** One backbone pair in each direction, and the same upgraded (tier enterprise). */
    public int backboneSharedBytes = 64 * 1024;
    public int backboneFastBytes = 256 * 1024;
    /** What one way over a backbone takes more while capacity is shared, in microseconds. */
    public int backboneExtraUs = 130_000;
    /** What a connected call takes in each direction, bytes a second. */
    public int callBytes = 4 * 1024;

    public TopologyLimits topology() {
        return new TopologyLimits(copperRun, fiberRun, backboneEnabled, apRange, towerRange, mastRange, maxMasts);
    }

    /** The effective limits a program may care about (Lua {@code trunkline.limits()}). */
    public Map<String, Object> describe() {
        var out = new LinkedHashMap<String, Object>();
        out.put("maxDatagram", maxDatagram);
        out.put("maxSockets", maxSockets);
        out.put("datagramQueue", datagramQueue);
        out.put("datagramQueueBytes", datagramQueueBytes);
        out.put("defaultBacklog", defaultBacklog);
        out.put("maxBacklog", maxBacklog);
        out.put("mss", mss);
        out.put("window", window);
        out.put("connectTimeout", connectTimeoutTicks / 20.0);
        out.put("retries", retries);
        out.put("ttl", ttl);
        out.put("pingTimeout", pingTimeoutTicks / 20.0);
        out.put("maxProbes", maxProbes);
        out.put("maxHostRoutes", maxHostRoutes);
        out.put("packetsPerTick", hostPacketsPerTick);
        out.put("packetBurst", hostPacketBurst);
        out.put("broadcastPerSecond", broadcastPerSecond);
        out.put("maxRandomBytes", dev.trunkline.core.security.Crypto.MAX_RANDOM_BYTES);
        out.put("maxPasswordIterations", dev.trunkline.core.security.Crypto.MAX_ITERATIONS);
        return out;
    }
}
