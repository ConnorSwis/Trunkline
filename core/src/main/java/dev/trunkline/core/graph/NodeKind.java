package dev.trunkline.core.graph;

public enum NodeKind {
    CABLE, NIC, ROUTER, SWITCH, ACCESS_POINT, TOWER, TOWER_MAST, BACKBONE, REGISTRY, PHONE, LOCKER,
    /** A cable tap: copies what passes its stretch of cable. */
    TAP,
    /** A network relay: redstone on the network. */
    RELAY;

    /** Passes frames between its faces and links (one broadcast domain). */
    public boolean passesThrough() {
        return this == SWITCH || this == ACCESS_POINT || this == TOWER || this == BACKBONE;
    }

    /** An endpoint with one address. */
    public boolean isLeaf() {
        return this == NIC || this == REGISTRY || this == PHONE || this == LOCKER
                || this == TAP || this == RELAY;
    }
}
