package dev.trunkline.core.nat;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.Proto;

/** Outside ports {@code first} to {@code last} lead to {@code to}, starting at its port {@code toPort}. */
public record PortForward(Proto proto, int first, int last, Ip4 to, int toPort, String name) {
    public static final int MAX_NAME = 64;

    public PortForward {
        if (proto != Proto.DATAGRAM && proto != Proto.STREAM) {
            throw new NetException("invalid", "forwards are for datagram or stream ports");
        }
        if (first < 1 || last < first || last > 65535) throw new NetException("invalid", "ports are 1 to 65535");
        if (toPort < 1 || toPort > 65535 - (last - first)) throw new NetException("invalid", "ports are 1 to 65535");
        if (to == null) throw new NetException("invalid", "a forward needs an inside address");
        if (name == null) name = "";
        if (name.length() > MAX_NAME || name.chars().anyMatch(c -> c < 32 || c == 127)) {
            throw new NetException("invalid", "a name is up to " + MAX_NAME + " characters");
        }
    }
}
