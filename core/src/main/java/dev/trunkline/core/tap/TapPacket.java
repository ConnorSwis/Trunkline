package dev.trunkline.core.tap;

/**
 * A copy of one packet which passed a cable tap. {@code time} is UTC epoch milliseconds, {@code proto} is
 * "datagram", "stream", "icmp" or "dhcp", ports are 0 where there are none, {@code size} is the whole packet in
 * bytes and {@code data} a copy of its payload (ciphertext stays ciphertext), at most {@link #MAX_DATA} bytes.
 */
public record TapPacket(long time, String proto, String src, String dst, int srcPort, int dstPort, int size,
        byte[] data) {
    public static final int MAX_DATA = 8192;
}
