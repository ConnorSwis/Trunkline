package dev.trunkline.core.router;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.PortRef;

/**
 * A route. {@code face} is the outgoing port (-1 when a static gateway is currently unreachable); {@code next}
 * is the next router's port, or null when the destination is on the connected segment.
 */
public record RouteEntry(Cidr prefix, Ip4 gateway, int face, PortRef next, int metric, Source source) {
    public enum Source {
        CONNECTED, STATIC, AUTO
    }

    /** Longest prefix first, then connected, static, automatic, then metric. */
    public boolean betterThan(RouteEntry other) {
        if (other == null) return true;
        if (prefix.prefix() != other.prefix.prefix()) return prefix.prefix() > other.prefix.prefix();
        if (source != other.source) return source.compareTo(other.source) < 0;
        return metric < other.metric;
    }
}
