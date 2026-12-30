package dev.trunkline.core.engine;

/** Why a packet or operation failed. {@link #code} is the stable Lua error code. */
public enum DropReason {
    NO_INTERFACE("link_down", "no network interface"),
    LINK_DOWN("link_down", "no link"),
    NO_ADDRESS("no_address", "no usable address"),
    ADDRESS_CONFLICT("no_address", "duplicate address"),
    NO_ROUTE("no_route", "no route to destination"),
    UNREACHABLE("unreachable", "destination does not answer on its segment"),
    PARTITIONED("unreachable", "path is partitioned"),
    HOST_DOWN("host_down", "destination computer is off or unloaded"),
    TTL_EXPIRED("ttl_expired", "time to live expired"),
    TOO_LARGE("too_large", "packet too large"),
    RATE_LIMITED("rate_limited", "sending too fast"),
    QUEUE_FULL("queue_full", "queue full"),
    FIREWALL("firewall", "blocked by a firewall"),
    PORT_CLOSED("refused", "nothing is listening on the port"),
    SOCKET_FULL("limit", "receive queue or backlog full"),
    LOSS("timeout", "lost in transit"),
    MALFORMED("invalid", "malformed packet"),
    TRANSIT("no_transit", "no agreement to carry this traffic"),
    SUSPENDED("suspended", "service is suspended"),
    ROUTE_LOOP("loop", "the packet went round in a circle"),
    CARRIER("carrier_denied", "this mast does not serve your carrier"),
    /** No service for this device here: only the free addresses answer. */
    RESTRICTED("restricted", "this device has no service on this network"),
    NAT_FULL("nat_full", "the router's connection table is full"),
    NAT_REFUSED("nat_refused", "the router does not let that in from outside"),
    NO_COVERAGE("no_coverage", "no mast or access point in reach"),
    /** A router or switch waits for its owner to approve this device. */
    NOT_APPROVED("not_approved", "this device is waiting for approval"),
    /** A customer of an access router sent with an address which is not its own. */
    SOURCE("denied", "that source address is not yours");

    public final String code;
    public final String message;

    DropReason(String code, String message) {
        this.code = code;
        this.message = message;
    }
}
