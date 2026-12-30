package dev.trunkline.core.host;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.DropReason;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.engine.Packet;
import dev.trunkline.core.engine.Proto;
import java.util.TreeMap;

/**
 * One reliable byte stream: handshake, cumulative acknowledgement, retransmission with backoff, reordering,
 * receive-window backpressure, half close and reset. Sequence numbers are 64 bit and never wrap.
 */
final class StreamConnection {
    enum State {
        SYN_SENT, SYN_RECEIVED, ESTABLISHED, TIME_WAIT, CLOSED
    }

    record Key(int localPort, Ip4 remote, int remotePort) {
    }

    final HostStack host;
    final Key key;
    final Ip4 localAddress;
    State state;
    /** Program handle, or 0 before accept and after close. */
    int sid;
    /** The listener that is still holding this connection, if not yet accepted. */
    HostStack.Listener listener;
    /** The host at the other end, for connections accepted from one. */
    int peerHost;
    /** The TLS layer over this connection, if the program asked for one. */
    SecureSocket secure;
    /** Bytes still to be sent before the FIN, beyond what fits the send buffer. */
    private byte[] tail;
    private int tailAt;

    private final ByteQueue sendBuffer;
    private final ByteQueue receiveBuffer;
    private final TreeMap<Long, byte[]> outOfOrder = new TreeMap<>();
    private final long initialSequence;
    private long bufferStart;
    private long unacknowledged;
    private long nextSequence;
    private long recoverUntil;
    private long receiveNext;
    private long peerFinSequence = -1;
    private long finSequence = -1;
    private int peerWindow;
    private int advertised;
    private boolean finQueued;
    private boolean finAcked;
    private boolean peerFinished;
    private int rto;
    private int retries;
    private int duplicateAcks;
    private long retransmitAt;
    private long deadline;
    private long lastHeard;
    private long lastProbe;
    private String softError;
    String error;
    private boolean readablePending;
    private boolean wantWritable;
    private boolean closedSent;

    StreamConnection(HostStack host, Key key, Ip4 localAddress, State state) {
        this.host = host;
        this.key = key;
        this.localAddress = localAddress;
        this.state = state;
        var limits = host.env.limits();
        sendBuffer = new ByteQueue(limits.window);
        receiveBuffer = new ByteQueue(limits.window);
        initialSequence = host.env.random().nextInt(1 << 30);
        unacknowledged = initialSequence;
        nextSequence = initialSequence + 1;
        bufferStart = initialSequence + 1;
        rto = limits.rtoTicks;
        lastHeard = host.env.now();
        advertised = limits.window;
    }

    private NetLimits limits() {
        return host.env.limits();
    }

    private long now() {
        return host.env.now();
    }

    // ---- opening ----

    void connect() {
        deadline = now() + limits().connectTimeoutTicks;
        sendSynchronise();
        arm();
    }

    void accept(Packet syn) {
        receiveNext = syn.seq + 1;
        peerWindow = syn.window;
        sendSynchronise();
        arm();
    }

    private void sendSynchronise() {
        boolean client = state == State.SYN_SENT;
        transmit(client ? Packet.SYN : Packet.SYN | Packet.ACK, initialSequence, null);
    }

    private void transmit(int flags, long sequence, byte[] data) {
        var packet = new Packet(Proto.STREAM, localAddress, key.remote, limits().ttl);
        packet.srcPort = key.localPort;
        packet.dstPort = key.remotePort;
        packet.flags = flags;
        packet.seq = sequence;
        packet.ack = receiveNext;
        advertised = receiveBuffer.free();
        packet.window = advertised;
        if (data != null) packet.data = data;
        var drop = host.env.send(host, packet);
        if (drop != null && drop != DropReason.LOSS) softError = drop.code;
    }

    private void acknowledge() {
        transmit(Packet.ACK, nextSequence, null);
    }

    private void arm() {
        retransmitAt = now() + rto + host.env.random().nextInt(rto / 4 + 1);
        host.due(retransmitAt);
    }

    private boolean inFlight() {
        return nextSequence > unacknowledged;
    }

    // ---- program side ----

    int send(byte[] data) {
        if (error != null) throw host.failure(error.equals("reset") ? "reset" : error);
        if (finQueued || state == State.CLOSED || state == State.TIME_WAIT) throw host.failure("closed");
        if (state != State.ESTABLISHED) {
            wantWritable = true;
            return 0;
        }
        int accepted = sendBuffer.write(data, 0, data.length);
        if (accepted < data.length) wantWritable = true;
        pump();
        return accepted;
    }

    byte[] receive(int max) {
        if (receiveBuffer.size() > 0) {
            var out = receiveBuffer.read(max);
            if (receiveBuffer.size() == 0) readablePending = false;
            // Tell a blocked sender that there is room again.
            if (state == State.ESTABLISHED && advertised < limits().mss && receiveBuffer.free() >= limits().mss) acknowledge();
            return out;
        }
        readablePending = false;
        if (error != null) throw host.failure(error.equals("reset") || error.equals("timeout") ? "reset" : "closed");
        if (peerFinished || state == State.CLOSED) throw host.failure("closed");
        return null;
    }

    /** The program now has a handle: report what arrived while the connection was waiting. */
    void accepted(int handle) {
        listener = null;
        sid = handle;
        if (receiveBuffer.size() > 0 || peerFinished) readableEvent();
        if (peerFinished) notifyClosed("closed");
    }

    boolean readable() {
        return receiveBuffer.size() > 0 || peerFinished || error != null || state == State.CLOSED;
    }

    boolean writable() {
        return state == State.ESTABLISHED && !finQueued && sendBuffer.free() > 0;
    }

    String stateName() {
        return switch (state) {
            case SYN_SENT, SYN_RECEIVED -> "connecting";
            case ESTABLISHED -> finQueued || peerFinished ? "closing" : "established";
            case TIME_WAIT, CLOSED -> "closed";
        };
    }

    void shutdown() {
        if (state == State.SYN_SENT || state == State.SYN_RECEIVED) throw host.failure("closed");
        if (finQueued || state != State.ESTABLISHED) return;
        finQueued = true;
        pump();
    }

    /** Sends {@code last}, however much room there is now, and then half closes. */
    void finishWith(byte[] last) {
        if (finQueued || state != State.ESTABLISHED) return;
        tail = last;
        tailAt = 0;
        finQueued = true;
        pump();
    }

    /** The program let go of the handle: finish sending in the background for a bounded time. */
    void close() {
        sid = 0;
        if (state == State.SYN_SENT || state == State.SYN_RECEIVED) {
            abort();
        } else if (state == State.ESTABLISHED) {
            deadline = now() + limits().lingerTicks;
            host.due(deadline);
            finQueued = true;
            pump();
        }
    }

    /** Sends a reset and forgets the connection. */
    void abort() {
        if (state != State.CLOSED && state != State.TIME_WAIT) transmit(Packet.RST | Packet.ACK, nextSequence, null);
        state = State.CLOSED;
        host.forget(this);
    }

    private void notifyClosed(String code) {
        if (sid != 0 && !closedSent) {
            closedSent = true;
            host.streamEvent(this, "trunkline_closed", sid, code);
        }
    }

    private void fail(String code) {
        error = code;
        state = State.CLOSED;
        outOfOrder.clear();
        host.forget(this);
        notifyClosed(code);
    }

    private void readableEvent() {
        if (sid != 0 && !readablePending) {
            readablePending = true;
            host.streamEvent(this, "trunkline_readable", sid);
        }
    }

    private void writableEvent() {
        if (sid != 0 && wantWritable && writable()) {
            wantWritable = false;
            host.streamEvent(this, "trunkline_writable", sid);
        }
    }

    // ---- wire side ----

    private void pump() {
        if (state != State.ESTABLISHED) return;
        while (true) {
            if (tail != null) {
                tailAt += sendBuffer.write(tail, tailAt, tail.length - tailAt);
                if (tailAt == tail.length) tail = null;
            }
            long offset = nextSequence - bufferStart;
            long unsent = sendBuffer.size() - offset;
            long room = unacknowledged + Math.min(peerWindow, limits().window) - nextSequence;
            if (unsent <= 0 || room <= 0) break;
            int length = (int) Math.min(Math.min(unsent, room), limits().mss);
            var data = sendBuffer.peek((int) offset, length);
            if (!inFlight()) arm();
            long sequence = nextSequence;
            nextSequence += length;
            transmit(Packet.ACK, sequence, data);
        }
        if (finQueued && tail == null && finSequence < 0 && nextSequence == bufferStart + sendBuffer.size()) {
            if (!inFlight()) arm();
            finSequence = nextSequence++;
            transmit(Packet.ACK | Packet.FIN, finSequence, null);
        } else if (!inFlight() && peerWindow == 0 && sendBuffer.size() > 0 && retransmitAt == 0) {
            arm(); // zero-window probe timer
        }
    }

    private void retransmitFirst() {
        if (state == State.SYN_SENT || state == State.SYN_RECEIVED) {
            sendSynchronise();
            return;
        }
        long offset = unacknowledged - bufferStart;
        if (offset >= 0 && offset < sendBuffer.size()) {
            long sent = nextSequence - unacknowledged - (finSequence >= 0 ? 1 : 0);
            transmit(Packet.ACK, unacknowledged, sendBuffer.peek((int) offset, (int) Math.min(limits().mss, sent)));
        } else if (finSequence >= 0 && !finAcked) {
            transmit(Packet.ACK | Packet.FIN, finSequence, null);
        }
    }

    void receive(Packet packet) {
        lastHeard = now();
        if ((packet.flags & Packet.RST) != 0) {
            // Accept a reset only if it belongs to this connection.
            boolean valid = state == State.SYN_SENT ? packet.ack == initialSequence + 1
                    : packet.seq >= receiveNext - limits().window && packet.seq <= receiveNext + limits().window
                            || packet.ack > initialSequence && packet.ack <= nextSequence;
            if (!valid) return;
            if (state == State.TIME_WAIT) {
                state = State.CLOSED;
                host.forget(this);
            } else {
                fail(state == State.SYN_SENT ? "refused" : "reset");
            }
            return;
        }
        if ((packet.flags & Packet.SYN) != 0) {
            synchronise(packet);
            return;
        }
        if (state == State.SYN_SENT) return;
        if (state == State.SYN_RECEIVED) {
            if (packet.ack != initialSequence + 1) return;
            established(packet);
            if (state == State.CLOSED) return;
        }
        if ((packet.flags & Packet.KEEPALIVE) != 0) {
            acknowledge();
            return;
        }
        acknowledged(packet);
        boolean hadContent = packet.data.length > 0 || (packet.flags & Packet.FIN) != 0;
        if (hadContent) accept(packet.seq, packet.data, (packet.flags & Packet.FIN) != 0);
        if (state == State.CLOSED) return;
        pump();
        writableEvent();
        if (state == State.ESTABLISHED && finAcked && peerFinished) {
            state = State.TIME_WAIT;
            deadline = now() + limits().timeWaitTicks;
            host.due(deadline);
            retransmitAt = 0;
        }
    }

    private void synchronise(Packet packet) {
        if (state == State.SYN_SENT) {
            if ((packet.flags & Packet.ACK) == 0 || packet.ack != initialSequence + 1) return;
            receiveNext = packet.seq + 1;
            established(packet);
            acknowledge();
            pump();
        } else if (state == State.SYN_RECEIVED) {
            sendSynchronise(); // our SYN-ACK was lost
        } else {
            acknowledge(); // a repeated SYN-ACK: our ACK was lost
        }
    }

    private void established(Packet packet) {
        state = State.ESTABLISHED;
        unacknowledged = initialSequence + 1;
        peerWindow = packet.window;
        retries = 0;
        rto = limits().rtoTicks;
        retransmitAt = 0;
        deadline = 0;
        softError = null;
        if (listener != null) {
            listener.established(this);
        } else if (sid != 0) {
            host.streamEvent(this, "trunkline_connected", sid);
            writableEvent();
        }
    }

    private void acknowledged(Packet packet) {
        if ((packet.flags & Packet.ACK) == 0 || packet.ack > nextSequence) return;
        boolean wasBlocked = peerWindow == 0;
        boolean sameWindow = packet.window == peerWindow;
        if (packet.ack > unacknowledged) {
            unacknowledged = packet.ack;
            long freed = Math.min(packet.ack - bufferStart, sendBuffer.size());
            sendBuffer.discard((int) freed);
            bufferStart += freed;
            if (finSequence >= 0 && packet.ack > finSequence) finAcked = true;
            peerWindow = packet.window;
            retries = 0;
            duplicateAcks = 0;
            rto = limits().rtoTicks;
            if (inFlight()) {
                arm();
                if (unacknowledged < recoverUntil) retransmitFirst();
            } else {
                retransmitAt = 0;
            }
        } else if (packet.ack == unacknowledged) {
            peerWindow = packet.window;
            if (packet.window == 0) {
                retries = 0; // the peer is alive, only full
            } else if (inFlight() && wasBlocked) {
                retransmitFirst();
            } else if (inFlight() && sameWindow && packet.data.length == 0 && ++duplicateAcks == 3) {
                recoverUntil = nextSequence;
                retransmitFirst();
            }
        }
    }

    private void accept(long sequence, byte[] data, boolean fin) {
        if (sid == 0 && listener == null && sequence + data.length > receiveNext && data.length > 0) {
            abort(); // nobody can ever read this
            return;
        }
        if (fin) peerFinSequence = sequence + data.length;
        long offset = sequence - receiveNext;
        int skip = offset < 0 ? (int) Math.min(-offset, data.length) : 0;
        long start = Math.max(0, offset);
        int length = (int) Math.min(data.length - skip, receiveBuffer.free() - start);
        boolean delivered = false;
        if (length > 0 && !peerFinished) {
            if (start == 0) {
                receiveBuffer.write(data, skip, length);
                receiveNext += length;
                delivered = true;
                while (!outOfOrder.isEmpty() && outOfOrder.firstKey() <= receiveNext) {
                    var next = outOfOrder.pollFirstEntry();
                    int overlap = (int) Math.min(receiveNext - next.getKey(), next.getValue().length);
                    receiveNext += receiveBuffer.write(next.getValue(), overlap, next.getValue().length - overlap);
                }
            } else if (outOfOrder.size() < 64) {
                var part = new byte[length];
                System.arraycopy(data, skip, part, 0, length);
                outOfOrder.merge(receiveNext + start, part, (a, b) -> a.length >= b.length ? a : b);
            }
        }
        boolean finishedNow = !peerFinished && peerFinSequence == receiveNext;
        if (finishedNow) {
            peerFinished = true;
            receiveNext++;
            outOfOrder.clear();
        }
        acknowledge();
        if (delivered || finishedNow) readableEvent();
        if (finishedNow) notifyClosed("closed");
    }

    /** An ICMP error about a packet of this connection. */
    void error(DropReason reason) {
        softError = reason.code;
        if (state == State.SYN_SENT
                && (reason == DropReason.NO_ROUTE || reason == DropReason.FIREWALL || reason == DropReason.TTL_EXPIRED
                || reason == DropReason.RESTRICTED)) {
            fail(reason.code);
        }
    }

    /** The next tick {@link #tick} has something to do, or {@link Long#MAX_VALUE}. */
    long nextDeadline(long now) {
        if (state == State.CLOSED) return Long.MAX_VALUE;
        long next = deadline != 0 ? deadline : Long.MAX_VALUE;
        if (retransmitAt != 0) next = Math.min(next, retransmitAt);
        if (state == State.ESTABLISHED && !inFlight() && !peerFinished) {
            long quiet = lastHeard + limits().keepaliveTicks;
            long step = Math.max(1, limits().keepaliveTicks / 4);
            next = Math.min(next, now < quiet ? quiet : Math.min(lastProbe + step, quiet + 3 * step));
        }
        return next;
    }

    void tick(long now) {
        if (state == State.CLOSED) return;
        if (deadline != 0 && now >= deadline) {
            if (state == State.TIME_WAIT) {
                state = State.CLOSED;
                host.forget(this);
            } else if (state == State.SYN_SENT) {
                fail(softError != null ? softError : "timeout");
            } else {
                abort();
            }
            return;
        }
        if (retransmitAt != 0 && now >= retransmitAt) {
            if (!inFlight()) {
                if (state == State.ESTABLISHED && peerWindow == 0 && sendBuffer.size() > 0) {
                    var probe = sendBuffer.peek(0, 1);
                    nextSequence++;
                    arm();
                    transmit(Packet.ACK, unacknowledged, probe);
                } else {
                    retransmitAt = 0;
                }
                return;
            }
            int allowed = state == State.ESTABLISHED ? limits().retries : limits().synRetries;
            if (++retries > allowed) {
                var code = softError != null && state != State.ESTABLISHED ? softError : "timeout";
                transmit(Packet.RST | Packet.ACK, nextSequence, null);
                fail(code);
                return;
            }
            rto = Math.min(limits().rtoMaxTicks, Math.max(limits().rtoMinTicks, rto * 2));
            recoverUntil = nextSequence;
            arm();
            retransmitFirst();
            return;
        }
        // Detect a peer that vanished while the connection was idle.
        if (state == State.ESTABLISHED && !inFlight() && !peerFinished) {
            long silent = now - lastHeard;
            long step = Math.max(1, limits().keepaliveTicks / 4);
            if (silent >= limits().keepaliveTicks + 3 * step) {
                transmit(Packet.RST | Packet.ACK, nextSequence, null);
                fail("timeout");
            } else if (silent >= limits().keepaliveTicks && now - lastProbe >= step) {
                lastProbe = now;
                transmit(Packet.ACK | Packet.KEEPALIVE, nextSequence, null);
            }
        }
    }
}
