package dev.trunkline.core.host;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.secure.SecureStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The TLS layer of one stream socket. All cryptography runs on the caller's thread or on a worker, never under
 * the engine lock. Lock order: this object, then the engine; so nothing here may be entered holding the engine
 * lock except {@link #tick}, {@link #schedule} and the volatile getters.
 */
final class SecureSocket {
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(2, task -> {
        var thread = new Thread(task, "trunkline-tls");
        thread.setDaemon(true);
        return thread;
    });
    private static final String HANDSHAKING = "handshaking";
    private static final String OPEN = "open";
    private static final String FAILED = "failed";

    private final HostStack host;
    private final StreamConnection connection;
    private final int sid;
    private final boolean client;
    private final SecureStream stream;
    private final long deadline;
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private final AtomicReference<String> phase = new AtomicReference<>(HANDSHAKING);
    private volatile String error;
    private volatile boolean readable;
    private volatile boolean writable;
    // guarded by this
    private boolean networkEnded;
    private boolean shutDown;
    private boolean finished;
    private boolean readablePending;
    private boolean wantWritable;
    private boolean closedSent;

    SecureSocket(HostStack host, StreamConnection connection, int sid, boolean client, SecureStream stream,
            long deadline) {
        this.host = host;
        this.connection = connection;
        this.sid = sid;
        this.client = client;
        this.stream = stream;
        this.deadline = deadline;
    }

    boolean failed() {
        return phase.get().equals(FAILED);
    }

    /** "handshaking", "open" or null. */
    String phase() {
        var now = phase.get();
        return now.equals(FAILED) ? null : now;
    }

    boolean readable() {
        return readable;
    }

    boolean writable() {
        return writable;
    }

    /** Something happened on the connection: look at it soon, on a worker. */
    void schedule() {
        if (scheduled.compareAndSet(false, true)) {
            WORKERS.execute(() -> {
                scheduled.set(false);
                try {
                    synchronized (this) {
                        pump();
                    }
                } catch (RuntimeException e) {
                    System.getLogger("trunkline").log(System.Logger.Level.ERROR, "Secure stream failed", e);
                }
            });
        }
    }

    /** The name the other end asked for, or null. */
    String serverName() {
        return stream.serverName();
    }

    long deadline() {
        return deadline;
    }

    /** The handshake limit. Called with the engine lock held. */
    void tick(long now) {
        if (now >= deadline && phase.compareAndSet(HANDSHAKING, FAILED)) {
            error = "tls_failed";
            connection.abort();
            host.env.emit(host, "trunkline_closed", sid, "tls_failed");
        }
    }

    synchronized int send(byte[] data) {
        pump();
        if (failed()) throw host.failure(error == null ? "tls_failed" : error);
        if (shutDown || stream.state() == SecureStream.State.CLOSED) throw host.failure("closed");
        int taken = stream.write(data);
        if (taken < data.length) wantWritable = true;
        pump();
        return taken;
    }

    synchronized byte[] receive(int max) {
        pump();
        var out = stream.read(max);
        if (stream.available() == 0) readablePending = false;
        if (out != null) {
            pump();
            return out;
        }
        if (failed()) throw host.failure(error == null ? "tls_failed" : error);
        if (stream.inboundClosed()) throw host.failure("closed");
        return null;
    }

    synchronized void shutdown() {
        pump();
        if (phase.get().equals(HANDSHAKING)) throw host.failure("closed");
        if (failed() || shutDown) return;
        shutDown = true;
        stream.closeOutput();
        var goodbye = stream.peekOutput(stream.outputSize());
        stream.consumeOutput(goodbye.length);
        host.env.locked(() -> {
            if (host.holds(sid, connection)) connection.finishWith(goodbye);
            return null;
        });
        writable = false;
    }

    /** The program is closing the socket. */
    synchronized void finish() {
        if (phase.get().equals(OPEN)) shutdown();
        finished = true;
    }

    /** Moves bytes both ways and tells the program what changed. */
    private void pump() {
        if (finished) return;
        boolean moved = true;
        while (moved) {
            moved = false;
            int room = stream.networkRoom();
            if (room > 0 && !networkEnded) {
                var data = host.env.locked(() -> fromNetwork(Math.min(room, 16 * 1024)));
                if (data != null && data.length > 0) {
                    stream.feed(data);
                    moved = true;
                } else if (data != null) {
                    var code = host.env.locked(() -> connection.error);
                    stream.endOfInput(code);
                }
            }
            moved |= flush();
        }
        publish();
    }

    /** Bytes from the connection; null for none yet, empty at the end. Engine lock held. */
    private byte[] fromNetwork(int max) {
        if (!host.holds(sid, connection)) return null;
        try {
            return connection.receive(max);
        } catch (NetException e) {
            networkEnded = true;
            return new byte[0];
        }
    }

    private boolean flush() {
        boolean moved = false;
        while (stream.outputSize() > 0 && !shutDown) {
            var chunk = stream.peekOutput(4096);
            int sent = host.env.locked(() -> {
                if (!host.holds(sid, connection)) return 0;
                try {
                    return connection.send(chunk);
                } catch (NetException e) {
                    return -1;
                }
            });
            if (sent < 0) {
                stream.consumeOutput(stream.outputSize());
                break;
            }
            stream.consumeOutput(sent);
            moved |= sent > 0;
            if (sent < chunk.length) break;
        }
        return moved;
    }

    private void publish() {
        boolean opened = false;
        String closed = null;
        if (stream.error() != null) {
            var before = phase.getAndSet(FAILED);
            if (!before.equals(FAILED)) {
                error = stream.error();
                closed = error;
                // The alert, if there is one, goes out before the end.
                var alert = stream.peekOutput(stream.outputSize());
                stream.consumeOutput(alert.length);
                host.env.locked(() -> {
                    if (host.holds(sid, connection)) connection.finishWith(alert);
                    return null;
                });
            }
        } else if (stream.state() != SecureStream.State.HANDSHAKING && phase.compareAndSet(HANDSHAKING, OPEN)) {
            opened = true;
        }
        if (stream.inboundClosed() && !failed()) closed = "closed";
        readable = stream.available() > 0 || stream.inboundClosed() || failed();
        writable = phase.get().equals(OPEN) && !shutDown && stream.writable();

        boolean tellReadable = !failed() && !readablePending && (stream.available() > 0 || stream.inboundClosed());
        boolean tellWritable = wantWritable && writable && !opened;
        boolean tellClosed = closed != null && !closedSent;
        boolean first = opened;
        var code = closed;
        if (tellReadable) readablePending = true;
        if (tellWritable || first) wantWritable = false;
        if (tellClosed) closedSent = true;
        if (!(first || tellReadable || tellWritable || tellClosed)) return;
        host.env.locked(() -> {
            if (!host.holds(sid, connection)) return null;
            if (first) host.env.emit(host, client ? "trunkline_connected" : "trunkline_writable", sid);
            if (tellReadable) host.env.emit(host, "trunkline_readable", sid);
            if (tellWritable) host.env.emit(host, "trunkline_writable", sid);
            if (tellClosed) host.env.emit(host, "trunkline_closed", sid, code);
            return null;
        });
    }
}
