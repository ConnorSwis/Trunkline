package dev.trunkline.core.host;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.DropReason;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.Packet;
import dev.trunkline.core.engine.Proto;
import dev.trunkline.core.secure.SecureStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import java.util.function.LongConsumer;

/**
 * The network stack of one computer (or built-in Java host): its interfaces, routes, sockets and probes. These
 * are the operations of docs/LUA_API.md. Expected failures throw {@link NetException}.
 * Every public method takes the engine lock and never blocks.
 */
public final class HostStack {
    public record Opened(int id, int port) {
    }

    public record Datagram(Ip4 address, int port, byte[] data) {
    }

    public record Accepted(int id, Ip4 address, int port) {
    }

    private static final int FIRST_EPHEMERAL = 49152;

    private abstract static class Socket {
        int sid;
    }

    private static final class DatagramSocket extends Socket {
        int port;
        final ArrayDeque<Datagram> queue = new ArrayDeque<>();
        int bytes;
        boolean pending;
    }

    static final class Listener extends Socket {
        final HostStack host;
        final int port;
        final int backlog;
        final ArrayDeque<StreamConnection> ready = new ArrayDeque<>();
        int halfOpen;
        boolean pending;

        private Listener(HostStack host, int port, int backlog) {
            this.host = host;
            this.port = port;
            this.backlog = backlog;
        }

        void established(StreamConnection connection) {
            halfOpen--;
            ready.add(connection);
            if (!pending) {
                pending = true;
                host.env.emit(host, "trunkline_accept", sid);
            }
        }
    }

    private static final class Stream extends Socket {
        StreamConnection connection;
    }

    /** A ping (trace false) or traceroute in progress. */
    private static final class Probe {
        int id;
        Ip4 target;
        boolean trace;
        int ttl;
        long sentAt;
        long deadline;
        int silent;
        DropReason failed;
        final List<Map<String, Object>> hops = new ArrayList<>();
    }

    public final int id;
    final HostEnv env;
    /** Engine-internal. */
    public final Map<String, NetIf> interfaces = new LinkedHashMap<>();
    /** Engine-internal: static routes added by the program. */
    public final List<HostRoute> staticRoutes = new ArrayList<>();
    /** Engine-internal: the packet rate limiters. */
    public double sendTokens;
    public double broadcastTokens;
    public long tokensAt;
    /** Engine-internal: the rate limiter of settings changes. */
    public double settingsTokens;
    public long settingsAt;

    /** Told the tick at which something of this host is next due. */
    private LongConsumer waker = tick -> {
    };
    private Runnable listenerChanged = () -> {
    };
    /** Engine-internal: the place of this host among all, so that hosts due together are served in a fixed order. */
    public long order;

    private boolean running = true;
    private volatile HostListener listener;
    private final Map<Integer, Socket> sockets = new LinkedHashMap<>();
    private final Map<Integer, DatagramSocket> datagramPorts = new LinkedHashMap<>();
    private final Map<Integer, ServicePort> services = new LinkedHashMap<>();
    private final Map<Integer, IntConsumer> movable = new LinkedHashMap<>();
    private final Map<Integer, Listener> listeners = new LinkedHashMap<>();
    private final Map<StreamConnection.Key, StreamConnection> connections = new LinkedHashMap<>();
    private final Map<Integer, Probe> probes = new LinkedHashMap<>();
    private int nextSocket = 1;
    private int nextProbe = 1;
    private int nextEphemeral = FIRST_EPHEMERAL;

    public HostStack(int id, HostEnv env) {
        this.id = id;
        this.env = env;
        this.sendTokens = env.limits().hostPacketBurst;
        this.broadcastTokens = env.limits().broadcastBurst;
        this.settingsTokens = env.limits().settingsBurst;
    }

    /** Engine-internal: how this host asks to be looked at, and tells that it got or lost a listener. */
    public void schedule(LongConsumer waker, Runnable listenerChanged) {
        this.waker = waker;
        this.listenerChanged = listenerChanged;
    }

    /**
     * The next tick this host has something to do, or {@link Long#MAX_VALUE} while it is dormant: the earliest
     * timer of a connection, a handshake or a ping or trace. Listeners and datagram sockets need nothing until a
     * packet arrives. Address leases are the engine's and not counted here.
     */
    public long nextWake() {
        return env.locked(() -> {
            if (!running) return Long.MAX_VALUE;
            long next = Long.MAX_VALUE;
            long now = env.now();
            for (var connection : connections.values()) next = Math.min(next, connection.nextDeadline(now));
            // A secure stream may still time out after its connection is gone.
            if (env.secureStreams().get() > 0) {
                for (var socket : sockets.values()) {
                    if (socket instanceof Stream s && s.connection.secure != null
                            && "handshaking".equals(s.connection.secure.phase())) {
                        next = Math.min(next, s.connection.secure.deadline());
                    }
                }
            }
            for (var probe : probes.values()) next = Math.min(next, probe.deadline);
            return next;
        });
    }

    /** A connection has set a timer. */
    void due(long tick) {
        waker.accept(tick);
    }

    NetException failure(String code) {
        var message = switch (code) {
            case "closed" -> "connection closed";
            case "reset" -> "connection reset";
            case "timeout" -> "timed out";
            default -> code.replace('_', ' ');
        };
        return new NetException(code, message);
    }

    // ---- lifecycle ----

    public boolean running() {
        return env.locked(() -> running);
    }

    public HostListener listener() {
        return listener;
    }

    public void setListener(HostListener listener) {
        env.locked(() -> {
            this.listener = listener;
            listenerChanged.run();
            return null;
        });
    }

    /** The computer turned on. */
    public void start() {
        env.locked(() -> {
            if (!running) {
                running = true;
                env.running(this, true);
            }
            return null;
        });
    }

    /** The computer turned off, rebooted or unloaded: every socket and probe is lost, as is added routing. */
    public void stop() {
        env.locked(() -> {
            if (running) env.stopping(this);
            running = false;
            services.clear();
            movable.clear();
            env.secureStreams().addAndGet(-secureCount());
            sockets.clear();
            datagramPorts.clear();
            listeners.clear();
            connections.clear();
            probes.clear();
            staticRoutes.clear();
            env.running(this, false);
            return null;
        });
    }

    // ---- interfaces and routes ----

    public List<InterfaceInfo> interfaces() {
        return env.locked(() -> env.interfaces(this));
    }

    public void configureDhcp(String name) {
        env.locked(() -> {
            env.configure(this, name, false, null, null, List.of());
            return null;
        });
    }

    public void configureStatic(String name, Cidr address, Ip4 gateway, List<Ip4> dns) {
        env.locked(() -> {
            env.configure(this, name, true, address, gateway, dns);
            return null;
        });
    }

    public void renew(String name) {
        env.locked(() -> {
            env.renew(this, name);
            return null;
        });
    }

    public void release(String name) {
        env.locked(() -> {
            env.release(this, name);
            return null;
        });
    }

    public List<HostRoute> routes() {
        return env.locked(() -> env.routes(this));
    }

    public void addRoute(Cidr prefix, Ip4 gateway, int metric) {
        env.locked(() -> {
            var canonical = prefix.canonical();
            if (metric < 0 || metric > 1000) throw new NetException("invalid", "metric must be 0..1000");
            var via = env.interfaces(this).stream()
                    .filter(i -> i.up() && i.address() != null && i.address().contains(gateway))
                    .findFirst()
                    .orElseThrow(() -> new NetException("unreachable", "gateway is not on a connected subnet"));
            if (staticRoutes.stream().anyMatch(r -> r.prefix().equals(canonical))) {
                throw new NetException("exists", "a route for this prefix exists");
            }
            if (staticRoutes.size() >= env.limits().maxHostRoutes) throw new NetException("limit", "too many routes");
            staticRoutes.add(new HostRoute(canonical, gateway, via.name(), metric, "static"));
            return null;
        });
    }

    public void removeRoute(Cidr prefix) {
        env.locked(() -> {
            if (!staticRoutes.removeIf(r -> r.prefix().equals(prefix.canonical()))) {
                throw new NetException("not_found", "no such route");
            }
            return null;
        });
    }

    public Map<String, Object> provision() {
        return env.locked(() -> env.provision(this));
    }

    // ---- wireless networks ----

    public List<WirelessNetwork> networks(String name) {
        return env.locked(() -> env.networks(this, name));
    }

    /** Uses the network {@code ssid} from now on. {@code key} is "" for an open one. */
    public void join(String name, String ssid, String key) {
        env.locked(() -> {
            env.join(this, name, ssid, key);
            return null;
        });
    }

    /** Back to the nearest open network. */
    public void leave(String name) {
        env.locked(() -> {
            env.leave(this, name);
            return null;
        });
    }

    // ---- service ports (engine-internal; call with the engine lock held) ----

    /**
     * Serves a datagram port from Java. {@code preferred} is taken if free, else (or if 0) an ephemeral port.
     * Returns the port.
     */
    public int openService(int preferred, ServicePort service) {
        int port = preferred != 0 && !portBusy(Proto.DATAGRAM, preferred) ? preferred : ephemeral(Proto.DATAGRAM);
        services.put(port, service);
        return port;
    }

    /**
     * As {@link #openService(int, ServicePort)}, for a service which gives its port up to a program which asks for
     * it: it moves to a free port and {@code moved} is told which.
     */
    public int openService(int preferred, ServicePort service, IntConsumer moved) {
        int port = openService(preferred, service);
        movable.put(port, moved);
        return port;
    }

    public void closeService(int port) {
        services.remove(port);
        movable.remove(port);
    }

    /** Returns why the datagram could not leave this host, or null. */
    public DropReason sendService(int localPort, Ip4 address, int port, byte[] data) {
        var packet = new Packet(Proto.DATAGRAM, Ip4.ANY, address, env.limits().ttl);
        packet.srcPort = localPort;
        packet.dstPort = port;
        packet.data = data.clone();
        return env.send(this, packet);
    }

    // ---- sockets ----

    private <S extends Socket> S socket(int sid, Class<S> type) {
        var socket = sockets.get(sid);
        if (socket == null) throw new NetException("closed", "no such socket");
        if (!type.isInstance(socket)) throw new NetException("invalid", "wrong socket type");
        return type.cast(socket);
    }

    private void checkSocketLimit() {
        if (sockets.size() >= env.limits().maxSockets) throw new NetException("limit", "too many sockets");
    }

    private <S extends Socket> S add(S socket) {
        socket.sid = nextSocket++;
        sockets.put(socket.sid, socket);
        return socket;
    }

    private static void checkPort(int port) {
        if (port < 1 || port > 65535) throw new NetException("invalid", "port must be 1..65535");
    }

    private boolean portBusy(Proto proto, int port) {
        if (proto == Proto.DATAGRAM) return datagramPorts.containsKey(port) || services.containsKey(port);
        return listeners.containsKey(port) || connections.keySet().stream().anyMatch(k -> k.localPort() == port);
    }

    private int ephemeral(Proto proto) {
        for (int i = 0; i < 65536 - FIRST_EPHEMERAL; i++) {
            int port = nextEphemeral;
            nextEphemeral = nextEphemeral == 65535 ? FIRST_EPHEMERAL : nextEphemeral + 1;
            if (!portBusy(proto, port)) return port;
        }
        throw new NetException("limit", "no free port");
    }

    /** Port 0 picks an ephemeral port. */
    public Opened datagramOpen(int port) {
        return env.locked(() -> {
            if (port != 0) {
                checkPort(port);
                var moved = movable.remove(port);
                if (moved != null) {
                    int next = ephemeral(Proto.DATAGRAM);
                    services.put(next, services.remove(port));
                    movable.put(next, moved);
                    moved.accept(next);
                }
                if (portBusy(Proto.DATAGRAM, port)) throw new NetException("in_use", "port in use");
            }
            checkSocketLimit();
            var socket = add(new DatagramSocket());
            socket.port = port != 0 ? port : ephemeral(Proto.DATAGRAM);
            datagramPorts.put(socket.port, socket);
            return new Opened(socket.sid, socket.port);
        });
    }

    public void datagramSend(int sid, Ip4 address, int port, byte[] data) {
        env.locked(() -> {
            var socket = socket(sid, DatagramSocket.class);
            checkPort(port);
            if (data.length > env.limits().maxDatagram) throw new NetException(DropReason.TOO_LARGE);
            var packet = new Packet(Proto.DATAGRAM, Ip4.ANY, address, env.limits().ttl);
            packet.srcPort = socket.port;
            packet.dstPort = port;
            packet.data = data.clone();
            var drop = env.send(this, packet);
            // Loss further along is invisible to an unreliable sender; local conditions are reported.
            if (drop == DropReason.NO_INTERFACE || drop == DropReason.LINK_DOWN || drop == DropReason.NO_ADDRESS
                    || drop == DropReason.NO_ROUTE || drop == DropReason.RATE_LIMITED || drop == DropReason.QUEUE_FULL) {
                throw new NetException(drop);
            }
            return null;
        });
    }

    /** Null when nothing is queued. */
    public Datagram datagramReceive(int sid) {
        return env.locked(() -> {
            var socket = socket(sid, DatagramSocket.class);
            var next = socket.queue.poll();
            if (next != null) socket.bytes -= next.data().length;
            if (socket.queue.isEmpty()) socket.pending = false;
            return next;
        });
    }

    public int connect(Ip4 address, int port) {
        return env.locked(() -> {
            checkPort(port);
            checkSocketLimit();
            if (address.equals(Ip4.BROADCAST) || address.equals(Ip4.ANY)) throw new NetException("invalid", "not a host address");
            var source = env.sourceFor(this, address);
            var key = new StreamConnection.Key(ephemeral(Proto.STREAM), address, port);
            var connection = new StreamConnection(this, key, source, StreamConnection.State.SYN_SENT);
            var socket = add(new Stream());
            socket.connection = connection;
            connection.sid = socket.sid;
            connections.put(key, connection);
            connection.connect();
            waker.accept(env.now() + 1);
            return socket.sid;
        });
    }

    public int listen(int port, int backlog) {
        return env.locked(() -> {
            checkPort(port);
            if (backlog < 1 || backlog > env.limits().maxBacklog) throw new NetException("invalid", "invalid backlog");
            if (listeners.containsKey(port)) throw new NetException("in_use", "port in use");
            checkSocketLimit();
            var socket = add(new Listener(this, port, backlog));
            listeners.put(port, socket);
            return socket.sid;
        });
    }

    /** Null when no connection is waiting. */
    public Accepted accept(int sid) {
        return env.locked(() -> {
            var listening = socket(sid, Listener.class);
            if (listening.ready.isEmpty()) {
                listening.pending = false;
                return null;
            }
            checkSocketLimit();
            var connection = listening.ready.poll();
            if (listening.ready.isEmpty()) listening.pending = false;
            var socket = add(new Stream());
            socket.connection = connection;
            connection.accepted(socket.sid);
            return new Accepted(socket.sid, connection.key.remote(), connection.key.remotePort());
        });
    }

    /** For Java services: the host which opened an accepted connection. Addresses can be changed; this cannot. */
    public int peerHost(int sid) {
        return env.locked(() -> socket(sid, Stream.class).connection.peerHost);
    }

    /** Number of bytes taken; 0 means backpressure, wait for {@code trunkline_writable}. */
    public int send(int sid, byte[] data) {
        var secure = secureOf(sid);
        if (secure != null) return secure.send(data);
        return env.locked(() -> socket(sid, Stream.class).connection.send(data));
    }

    /** Null when nothing is buffered yet; throws "closed" or "reset" at the end. */
    public byte[] receive(int sid, int max) {
        if (max < 1) throw new NetException("invalid", "maxBytes must be positive");
        var secure = secureOf(sid);
        if (secure != null) return secure.receive(max);
        return env.locked(() -> {
            return socket(sid, Stream.class).connection.receive(max);
        });
    }

    public void shutdown(int sid) {
        var secure = secureOf(sid);
        if (secure != null) {
            secure.shutdown();
            return;
        }
        env.locked(() -> {
            socket(sid, Stream.class).connection.shutdown();
            return null;
        });
    }

    public void close(int sid) {
        // The goodbye is encrypted before the lock is taken.
        var secure = env.locked(() -> sockets.get(sid) instanceof Stream s ? s.connection.secure : null);
        if (secure != null) secure.finish();
        env.locked(() -> {
            var socket = sockets.remove(sid);
            switch (socket) {
                case null -> throw new NetException("closed", "no such socket");
                case DatagramSocket d -> datagramPorts.remove(d.port);
                case Listener l -> {
                    listeners.remove(l.port);
                    for (var connection : new ArrayList<>(connections.values())) {
                        if (connection.listener == l) connection.abort();
                    }
                }
                case Stream s -> {
                    if (s.connection.secure != null) env.secureStreams().decrementAndGet();
                    s.connection.close();
                    reapLingering();
                }
                default -> throw new AssertionError();
            }
            return null;
        });
    }

    /** Connections without a handle are bounded too. */
    private void reapLingering() {
        var lingering = connections.values().stream().filter(c -> c.sid == 0 && c.listener == null).toList();
        for (int i = 0; i < lingering.size() - env.limits().maxSockets; i++) lingering.get(i).abort();
    }

    private SocketInfo describe(Socket socket) {
        var local = env.interfaces(this).stream().filter(i -> i.up() && i.address() != null)
                .map(i -> i.address().address()).findFirst().orElse(Ip4.ANY);
        return switch (socket) {
            case DatagramSocket d -> new SocketInfo(d.sid, "datagram", "open", local, d.port, null, 0, !d.queue.isEmpty(), true, null, null);
            case Listener l -> new SocketInfo(l.sid, "listener", "listening", local, l.port, null, 0, !l.ready.isEmpty(), false, null, null);
            case Stream s -> {
                var c = s.connection;
                var secure = c.secure;
                var state = secure != null && secure.failed() ? "closed" : c.stateName();
                yield new SocketInfo(s.sid, "stream", state, c.localAddress, c.key.localPort(), c.key.remote(),
                        c.key.remotePort(), secure != null ? secure.readable() : c.readable(),
                        secure != null ? secure.writable() : c.writable(), secure != null ? secure.phase() : null,
                        secure != null ? secure.serverName() : null);
            }
            default -> throw new AssertionError();
        };
    }

    public SocketInfo socket(int sid) {
        return env.locked(() -> describe(socket(sid, Socket.class)));
    }

    public List<SocketInfo> sockets() {
        return env.locked(() -> sockets.values().stream().map(this::describe).toList());
    }

    // ---- secure streams ----

    /** TLS 1.3 as the connecting end: the certificate must be for {@code name}, signed by {@code ownerPublic}. */
    public void secureClient(int sid, String name, byte[] ownerPublic) {
        secure(sid, true, SecureStream.client(name, ownerPublic));
    }

    /** TLS 1.3 as the accepting end. */
    public void secureServer(int sid, byte[] certificate, byte[] siteSeed) {
        secure(sid, false, SecureStream.server(certificate, siteSeed));
    }

    private void secure(int sid, boolean client, SecureStream stream) {
        env.locked(() -> {
            var connection = socket(sid, Stream.class).connection;
            if (connection.secure != null) throw new NetException("invalid", "already secure");
            if (connection.error != null) throw failure(connection.error);
            var limits = env.limits();
            if (secureCount() >= limits.maxSecurePerHost) throw new NetException("limit", "too many secure connections");
            if (env.secureStreams().get() >= limits.maxSecure) {
                throw new NetException("limit", "too many secure connections in this world");
            }
            env.secureStreams().incrementAndGet();
            connection.secure = new SecureSocket(this, connection, sid, client, stream,
                    env.now() + limits.secureHandshakeTicks);
            env.defer(connection.secure::schedule);
            waker.accept(env.now() + 1);
            return null;
        });
    }

    private int secureCount() {
        int count = 0;
        for (var socket : sockets.values()) {
            if (socket instanceof Stream s && s.connection.secure != null) count++;
        }
        return count;
    }

    private SecureSocket secureOf(int sid) {
        return env.locked(() -> socket(sid, Stream.class).connection.secure);
    }

    /** Whether the program still holds this connection under this handle. */
    boolean holds(int sid, StreamConnection connection) {
        return sockets.get(sid) instanceof Stream s && s.connection == connection;
    }

    /** A connection's own event: a secure one is told to the layer, which decides what the program hears. */
    void streamEvent(StreamConnection connection, String name, Object... args) {
        if (connection.secure == null) env.emit(this, name, args);
        else env.defer(connection.secure::schedule);
    }

    void forget(StreamConnection connection) {
        if (connections.remove(connection.key, connection) && connection.listener != null) {
            var owner = connection.listener;
            if (!owner.ready.remove(connection)) owner.halfOpen--;
        }
    }

    /** Diagnostics: whether a program holds the port open. */
    public boolean listening(int port) {
        return env.locked(() -> listeners.containsKey(port) || datagramPorts.containsKey(port)
                || services.containsKey(port));
    }

    // ---- ping and trace ----

    public int ping(Ip4 address, int ttl) {
        return env.locked(() -> {
            if (ttl < 1 || ttl > 255) throw new NetException("invalid", "ttl must be 1..255");
            return probe(address, false, ttl);
        });
    }

    public int trace(Ip4 address) {
        return env.locked(() -> probe(address, true, 1));
    }

    private int probe(Ip4 address, boolean trace, int ttl) {
        if (probes.size() >= env.limits().maxProbes) throw new NetException("limit", "too many pings in progress");
        if (address.equals(Ip4.BROADCAST) || address.equals(Ip4.ANY)) throw new NetException("invalid", "not a host address");
        env.sourceFor(this, address);
        var probe = new Probe();
        probe.id = nextProbe++;
        probe.target = address;
        probe.trace = trace;
        probe.ttl = ttl;
        probes.put(probe.id, probe);
        sendProbe(probe);
        return probe.id;
    }

    /** The wire identifier carries the probe id and its TTL, so that late answers are not miscounted. */
    private static long wireId(Probe probe) {
        return (long) probe.id << 8 | probe.ttl;
    }

    private void sendProbe(Probe probe) {
        var packet = new Packet(Proto.ICMP, Ip4.ANY, probe.target, probe.ttl);
        packet.icmp = Packet.Icmp.ECHO_REQUEST;
        packet.probe = wireId(probe);
        probe.sentAt = env.now();
        probe.deadline = env.now() + (probe.trace ? env.limits().traceTimeoutTicks : env.limits().pingTimeoutTicks);
        var drop = env.send(this, packet);
        if (drop != null && drop != DropReason.LOSS) {
            probe.failed = drop;
            probe.deadline = env.now() + 1;
        }
        waker.accept(probe.deadline);
    }

    private void finishPing(Probe probe, boolean ok, Object result, String from) {
        probes.remove(probe.id);
        env.emit(this, "trunkline_ping", probe.id, ok, result, from);
    }

    private void finishTrace(Probe probe, String code) {
        probes.remove(probe.id);
        if (code == null) env.emit(this, "trunkline_trace", probe.id, probe.hops);
        else env.emit(this, "trunkline_trace", probe.id, probe.hops, code);
    }

    private void addHop(Probe probe, String address, long rtt) {
        var hop = new LinkedHashMap<String, Object>();
        hop.put("address", address);
        hop.put("rttMs", rtt);
        probe.hops.add(hop);
    }

    private void nextHop(Probe probe) {
        if (probe.ttl >= env.limits().ttl) {
            finishTrace(probe, "ttl_expired");
        } else {
            probe.ttl++;
            sendProbe(probe);
        }
    }

    private void probeAnswer(Packet packet) {
        var probe = probes.get((int) (packet.probe >>> 8));
        if (probe == null || probe.ttl != (int) (packet.probe & 255)) return;
        long rtt = (env.now() - probe.sentAt) * 50;
        boolean reply = packet.icmp == Packet.Icmp.ECHO_REPLY;
        if (reply && !packet.src.equals(probe.target)) return;
        var from = packet.src.toString();
        if (!probe.trace) {
            if (reply) finishPing(probe, true, rtt, from);
            else finishPing(probe, false, packet.reason.code, from);
            return;
        }
        probe.silent = 0;
        addHop(probe, from, rtt);
        if (reply) finishTrace(probe, null);
        else if (packet.reason == DropReason.TTL_EXPIRED) nextHop(probe);
        else finishTrace(probe, packet.reason.code);
    }

    private void probeTimeout(Probe probe) {
        if (probe.failed != null) {
            if (probe.trace) finishTrace(probe, probe.failed.code);
            else finishPing(probe, false, probe.failed.code, null);
        } else if (!probe.trace) {
            finishPing(probe, false, "timeout", null);
        } else {
            addHop(probe, "*", -1);
            if (++probe.silent >= 3) finishTrace(probe, "timeout");
            else nextHop(probe);
        }
    }

    // ---- engine side (call only with the engine lock held) ----

    public void tick(long now) {
        if (!running) return;
        if (env.secureStreams().get() > 0) {
            for (var socket : sockets.values()) {
                if (socket instanceof Stream s && s.connection.secure != null) s.connection.secure.tick(now);
            }
        }
        // Most computers have neither: nothing is copied for them.
        if (!connections.isEmpty()) {
            for (var connection : new ArrayList<>(connections.values())) connection.tick(now);
        }
        if (!probes.isEmpty()) {
            for (var probe : new ArrayList<>(probes.values())) {
                if (now >= probe.deadline) probeTimeout(probe);
            }
        }
    }

    /** Delivers a packet addressed to this computer. Returns why it was discarded, or null. */
    public DropReason deliver(Packet packet) {
        return switch (packet.proto) {
            case DATAGRAM -> deliverDatagram(packet);
            case STREAM -> deliverSegment(packet);
            case ICMP -> deliverIcmp(packet);
            case DHCP -> DropReason.MALFORMED;
        };
    }

    private DropReason deliverDatagram(Packet packet) {
        var service = services.get(packet.dstPort);
        if (service != null) {
            service.receive(packet.src, packet.srcPort, packet.data.clone());
            return null;
        }
        var socket = datagramPorts.get(packet.dstPort);
        if (socket == null) return DropReason.PORT_CLOSED;
        if (socket.queue.size() >= env.limits().datagramQueue
                || socket.bytes + packet.data.length > env.limits().datagramQueueBytes) {
            return DropReason.SOCKET_FULL;
        }
        socket.queue.add(new Datagram(packet.src, packet.srcPort, packet.data.clone()));
        socket.bytes += packet.data.length;
        if (!socket.pending) {
            socket.pending = true;
            env.emit(this, "trunkline_datagram", socket.sid);
        }
        return null;
    }

    private DropReason deliverSegment(Packet packet) {
        if (packet.dst.equals(Ip4.BROADCAST)) return DropReason.MALFORMED;
        var key = new StreamConnection.Key(packet.dstPort, packet.src, packet.srcPort);
        var connection = connections.get(key);
        if (connection != null) {
            if (!connection.localAddress.equals(packet.dst)) return DropReason.MALFORMED;
            connection.receive(packet);
            return null;
        }
        if ((packet.flags & Packet.RST) != 0) return null;
        var listening = listeners.get(packet.dstPort);
        if (listening != null && (packet.flags & (Packet.SYN | Packet.ACK)) == Packet.SYN) {
            if (listening.ready.size() + listening.halfOpen >= listening.backlog) return DropReason.SOCKET_FULL;
            connection = new StreamConnection(this, key, packet.dst, StreamConnection.State.SYN_RECEIVED);
            connection.listener = listening;
            connection.peerHost = packet.origin;
            listening.halfOpen++;
            connections.put(key, connection);
            connection.accept(packet);
            waker.accept(env.now() + 1);
            return null;
        }
        // No such connection: refuse it, so the peer does not wait for a timeout.
        var reset = new Packet(Proto.STREAM, packet.dst, packet.src, env.limits().ttl);
        reset.srcPort = packet.dstPort;
        reset.dstPort = packet.srcPort;
        reset.flags = Packet.RST | Packet.ACK;
        reset.seq = packet.ack;
        reset.ack = packet.seq + packet.data.length + ((packet.flags & Packet.SYN) != 0 ? 1 : 0);
        env.send(this, reset);
        return DropReason.PORT_CLOSED;
    }

    private DropReason deliverIcmp(Packet packet) {
        switch (packet.icmp) {
            case ECHO_REQUEST -> {
                var reply = new Packet(Proto.ICMP, packet.dst.equals(Ip4.BROADCAST) ? Ip4.ANY : packet.dst, packet.src,
                        env.limits().ttl);
                reply.icmp = Packet.Icmp.ECHO_REPLY;
                reply.probe = packet.probe;
                env.send(this, reply);
            }
            case ECHO_REPLY -> probeAnswer(packet);
            case ERROR -> {
                if (packet.errorProto == Proto.ICMP) {
                    probeAnswer(packet);
                } else if (packet.errorProto == Proto.STREAM) {
                    var connection = connections.get(
                            new StreamConnection.Key(packet.srcPort, packet.errorDst, packet.dstPort));
                    if (connection != null) connection.error(packet.reason);
                } else if (packet.errorProto == Proto.DATAGRAM) {
                    var service = services.get(packet.srcPort);
                    if (service != null) service.refused(packet.errorDst, packet.dstPort, packet.reason);
                }
            }
        }
        return null;
    }
}
