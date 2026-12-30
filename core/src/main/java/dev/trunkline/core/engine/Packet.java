package dev.trunkline.core.engine;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.dhcp.DhcpMessage;

/** A packet. Instances are copied whenever they are duplicated, so fields may be changed in place. */
public final class Packet implements Cloneable {
    public static final int SYN = 1, ACK = 2, FIN = 4, RST = 8, KEEPALIVE = 16;
    private static final byte[] EMPTY = {};
    private static final int HEADER_BYTES = 40;

    public enum Icmp {
        ECHO_REQUEST, ECHO_REPLY, ERROR
    }

    public Proto proto;
    public Ip4 src;
    public Ip4 dst;
    public int ttl;
    public int srcPort;
    public int dstPort;
    public byte[] data = EMPTY;

    // Stream
    public int flags;
    public long seq;
    public long ack;
    public int window;

    // ICMP: for ERROR, srcPort/dstPort/dst and errorProto describe the dropped packet.
    public Icmp icmp;
    public DropReason reason;
    public Proto errorProto;
    public Ip4 errorDst;
    public long probe;

    public DhcpMessage dhcp;

    /** The host this packet is charged to; used to share the network between senders. Never read from Lua. */
    public int origin;

    /**
     * The routers which have forwarded this packet, at most as many as its time to live. Replaced, never changed
     * in place, so that copies may share it.
     */
    long[] visited;

    /** The network card which put the packet on the network; null for what a router itself sends. */
    public dev.trunkline.core.addr.DeviceId sender;

    public Packet(Proto proto, Ip4 src, Ip4 dst, int ttl) {
        this.proto = proto;
        this.src = src;
        this.dst = dst;
        this.ttl = ttl;
    }

    boolean passed(long router) {
        if (visited != null) {
            for (var each : visited) if (each == router) return true;
        }
        return false;
    }

    void pass(long router) {
        var next = visited == null ? new long[1] : java.util.Arrays.copyOf(visited, visited.length + 1);
        next[next.length - 1] = router;
        visited = next;
    }

    public int size() {
        return HEADER_BYTES + data.length;
    }

    public Packet copy() {
        try {
            return (Packet) clone();
        } catch (CloneNotSupportedException e) {
            throw new AssertionError(e);
        }
    }
}
