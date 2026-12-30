package dev.trunkline.core.registry;

import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.host.HostListener;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.json.Json;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Serves a {@link RootRegistry} on a built-in host: the registry protocol on stream 43, DNS on datagram 53. */
public final class RegistryService implements HostListener {
    public static final int REGISTRY_PORT = 43;
    public static final int DNS_PORT = 53;
    private static final int MAX_LINE = 64 * 1024;
    private static final int MAX_REQUESTS = 32;
    private static final long IDLE_TICKS = 600;
    /** However busy, a connection ends after this long, and a request line must be complete sooner. */
    private static final long LIFETIME_TICKS = 2400;
    private static final long LINE_TICKS = 200;
    private static final int MAX_CONNECTIONS = 32;
    private static final int MAX_PER_SOURCE = 4;

    private static final class Connection {
        final RootRegistry.Session session = new RootRegistry.Session();
        final ByteArrayOutputStream line = new ByteArrayOutputStream();
        byte[] unsent = {};
        int requests;
        boolean closing;
        long lastActive;
        /** The host at the other end. */
        int source;
        long opened;
        long lineStarted;
    }

    private final NetEngine engine;
    private final HostStack host;
    private final RootRegistry registry;
    private final Map<Integer, Connection> connections = new LinkedHashMap<>();
    private final int listener;
    private final int dns;

    private RegistryService(NetEngine engine, HostStack host, RootRegistry registry) {
        this.engine = engine;
        this.host = host;
        this.registry = registry;
        dns = host.datagramOpen(DNS_PORT).id();
        listener = host.listen(REGISTRY_PORT, engine.limits().maxBacklog);
    }

    /** Opens the two sockets and takes over the host's events. */
    public static void install(NetEngine engine, HostStack host, RootRegistry registry) {
        host.setListener(new RegistryService(engine, host, registry));
    }

    @Override
    public void event(String name, Object... args) {
        engine.locked(() -> {
            try {
                switch (name) {
                    case "trunkline_datagram" -> serveDns();
                    case "trunkline_accept" -> acceptAll();
                    case "trunkline_readable" -> read((Integer) args[0]);
                    case "trunkline_writable" -> flush((Integer) args[0]);
                    case "trunkline_closed" -> drop((Integer) args[0]);
                    default -> {
                    }
                }
            } catch (NetException e) {
                // The connection went away between the event and now.
                if (args.length > 0 && args[0] instanceof Integer sid && connections.containsKey(sid)) drop(sid);
            }
            return null;
        });
    }

    @Override
    public void tick(long now) {
        acceptAll(); // connections left waiting while every socket was in use
        for (var entry : new ArrayList<>(connections.entrySet())) {
            var connection = entry.getValue();
            if (now - connection.lastActive > IDLE_TICKS || now - connection.opened > LIFETIME_TICKS
                    || connection.line.size() > 0 && now - connection.lineStarted > LINE_TICKS) {
                drop(entry.getKey());
            }
        }
    }

    private void serveDns() {
        for (var query = host.datagramReceive(dns); query != null; query = host.datagramReceive(dns)) {
            Object request;
            try {
                request = Json.parse(query.data(), engine.limits().maxDatagram);
            } catch (Json.JsonException e) {
                continue; // malformed input is dropped
            }
            var reply = registry.answer(request, engine.now());
            if (reply == null) continue;
            var bytes = Json.writeBytes(reply);
            if (bytes.length > engine.limits().maxDatagram) {
                reply.put("rc", "servfail");
                reply.put("an", java.util.List.of());
                reply.put("ns", java.util.List.of());
                reply.put("ar", java.util.List.of());
                bytes = Json.writeBytes(reply);
            }
            try {
                host.datagramSend(dns, query.address(), query.port(), bytes);
            } catch (NetException e) {
                // No route back, or too busy: the client retries.
            }
        }
    }

    private void acceptAll() {
        while (true) {
            HostStack.Accepted accepted;
            try {
                accepted = host.accept(listener);
            } catch (NetException e) {
                return; // socket limit: the rest wait in the backlog
            }
            if (accepted == null) return;
            var connection = new Connection();
            connection.opened = connection.lastActive = engine.now();
            connection.source = host.peerHost(accepted.id());
            var player = engine.ownerOfHost(connection.source);
            connection.session.identify("computer:" + connection.source, player.isEmpty() ? null : player);
            if (engine.ownerUnknownOnRadio(connection.source)) connection.session.nobody();
            connections.put(accepted.id(), connection);
            limit(connection.source);
            read(accepted.id());
        }
    }

    /**
     * Keeps one computer from taking every connection: it loses its oldest one above its share, and when the
     * registry is full the computer holding most loses one.
     */
    private void limit(int newest) {
        if (count(newest) > MAX_PER_SOURCE) dropOldest(newest);
        if (connections.size() > MAX_CONNECTIONS) {
            var heaviest = connections.values().stream().map(c -> c.source)
                    .max(java.util.Comparator.comparingLong(this::count)).orElseThrow();
            dropOldest(heaviest);
        }
    }

    private long count(int source) {
        return connections.values().stream().filter(c -> c.source == source).count();
    }

    private void dropOldest(int source) {
        for (var entry : connections.entrySet()) {
            if (entry.getValue().source == source) {
                drop(entry.getKey());
                return;
            }
        }
    }

    private void read(int sid) {
        var connection = connections.get(sid);
        if (connection == null) return;
        while (!connection.closing) {
            byte[] data;
            try {
                data = host.receive(sid, 4096);
            } catch (NetException e) {
                drop(sid); // the client closed or reset the connection
                return;
            }
            if (data == null) return;
            connection.lastActive = engine.now();
            for (byte b : data) {
                if (b != '\n') {
                    if (connection.line.size() >= MAX_LINE) {
                        connection.closing = true;
                        reply(sid, connection, RootRegistry.error("too_large", "line too long"));
                        return;
                    }
                    if (connection.line.size() == 0) connection.lineStarted = engine.now();
                    connection.line.write(b);
                    continue;
                }
                var line = connection.line.toByteArray();
                connection.line.reset();
                Map<String, Object> response;
                try {
                    response = registry.handle(connection.session, Json.parse(line, MAX_LINE), engine.now());
                } catch (Json.JsonException e) {
                    response = RootRegistry.error("invalid", "malformed JSON");
                }
                if (++connection.requests >= MAX_REQUESTS) connection.closing = true;
                reply(sid, connection, response);
                if (connection.closing) return;
            }
        }
    }

    private void reply(int sid, Connection connection, Map<String, Object> response) {
        var line = Json.writeBytes(response);
        var out = new byte[connection.unsent.length + line.length + 1];
        // A client that does not read its replies is cut off.
        if (out.length > 2 * MAX_LINE) {
            drop(sid);
            return;
        }
        System.arraycopy(connection.unsent, 0, out, 0, connection.unsent.length);
        System.arraycopy(line, 0, out, connection.unsent.length, line.length);
        out[out.length - 1] = '\n';
        connection.unsent = out;
        flush(sid);
    }

    private void flush(int sid) {
        var connection = connections.get(sid);
        if (connection == null) return;
        if (connection.unsent.length > 0) {
            int sent;
            try {
                sent = host.send(sid, connection.unsent);
            } catch (NetException e) {
                drop(sid);
                return;
            }
            connection.unsent = java.util.Arrays.copyOfRange(connection.unsent, sent, connection.unsent.length);
        }
        if (connection.closing && connection.unsent.length == 0) drop(sid);
    }

    private void drop(int sid) {
        if (connections.remove(sid) != null) {
            try {
                host.close(sid);
            } catch (NetException e) {
                // already gone
            }
        }
    }
}
