package dev.trunkline.core.router;

import dev.trunkline.core.graph.NodeSpec;

/**
 * The limits of a router or switch, from its {@code tier} attribute. Without the attribute it is {@link #STANDARD}:
 * equipment of old worlds. Rates are KiB a second.
 */
public enum RouterTier {
    BASIC(16, 256, 64, 64, 16, 2, 32),
    ADVANCED(64, 256, 256, 256, 32, 4, 64),
    ENTERPRISE(64, 1024, 1024, 1024, 64, 16, 256),
    CARRIER(64, 4096, 4096, 4096, 64, 32, 1024),
    STANDARD(64, 1024, 1024, 1024, 64, 16, 256);

    public final int copperKiB;
    public final int fiberKiB;
    public final int forwardKiB;
    public final int natEntries;
    public final int forwards;
    public final int peers;
    public final int peerRoutes;

    RouterTier(int copperKiB, int fiberKiB, int forwardKiB, int natEntries, int forwards, int peers, int peerRoutes) {
        this.copperKiB = copperKiB;
        this.fiberKiB = fiberKiB;
        this.forwardKiB = forwardKiB;
        this.natEntries = natEntries;
        this.forwards = forwards;
        this.peers = peers;
        this.peerRoutes = peerRoutes;
    }

    public int copperKiB() {
        return copperKiB;
    }

    public int fiberKiB() {
        return fiberKiB;
    }

    public int forwardKiB() {
        return forwardKiB;
    }

    public int natEntries() {
        return natEntries;
    }

    public int forwards() {
        return forwards;
    }

    public int peers() {
        return peers;
    }

    public int peerRoutes() {
        return peerRoutes;
    }

    public static RouterTier of(NodeSpec spec) {
        return switch (spec.attribute("tier")) {
            case "basic" -> BASIC;
            case "advanced" -> ADVANCED;
            case "enterprise" -> ENTERPRISE;
            case "carrier" -> CARRIER;
            default -> STANDARD;
        };
    }
}
