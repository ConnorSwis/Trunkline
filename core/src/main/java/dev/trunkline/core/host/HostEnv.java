package dev.trunkline.core.host;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.DropReason;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.engine.Packet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** What a {@link HostStack} needs from the engine that owns it. All but {@code locked} run under the lock. */
public interface HostEnv {
    <T> T locked(Supplier<T> action);

    long now();

    NetLimits limits();

    Random random();

    /**
     * Sends from this computer. A source of {@code 0.0.0.0} is filled in from the chosen interface. Returns
     * why the packet was not sent, or null.
     */
    DropReason send(HostStack host, Packet packet);

    /**
     * Lets {@code peer} reach a port of this computer through its home router for a while, and returns the port it
     * has to use; {@code localPort} when there is no translation.
     */
    default int expose(HostStack host, dev.trunkline.core.engine.Proto proto, int localPort, Ip4 peer, long ticks) {
        return localPort;
    }

    /** Ends what {@link #expose} opened for this peer. */
    default void unexpose(HostStack host, dev.trunkline.core.engine.Proto proto, int localPort, Ip4 peer) {
    }

    /** The source address that would be used to reach {@code destination}; throws if there is none. */
    Ip4 sourceFor(HostStack host, Ip4 destination);

    void emit(HostStack host, String name, Object... args);

    /** Runs a task after the lock is released. */
    void defer(Runnable task);

    /** How many secure streams exist in the world. */
    AtomicInteger secureStreams();

    List<InterfaceInfo> interfaces(HostStack host);

    void configure(HostStack host, String name, boolean staticMode, Cidr address, Ip4 gateway, List<Ip4> dns);

    void renew(HostStack host, String name);

    void release(HostStack host, String name);

    List<HostRoute> routes(HostStack host);

    void running(HostStack host, boolean running);

    Map<String, Object> provision(HostStack host);

    /** The computer is about to stop; its built-in services may still send. */
    void stopping(HostStack host);

    List<WirelessNetwork> networks(HostStack host, String name);

    void join(HostStack host, String name, String ssid, String key);

    void leave(HostStack host, String name);
}
