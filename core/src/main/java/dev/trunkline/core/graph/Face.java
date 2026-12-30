package dev.trunkline.core.graph;

/** Block faces, in the same ordinal order as Minecraft's Direction. A router's port number is the ordinal. */
public enum Face {
    DOWN(0, -1, 0), UP(0, 1, 0), NORTH(0, 0, -1), SOUTH(0, 0, 1), WEST(-1, 0, 0), EAST(1, 0, 0);

    public static final int ALL_MASK = 63;
    final int dx, dy, dz;

    Face(int dx, int dy, int dz) {
        this.dx = dx;
        this.dy = dy;
        this.dz = dz;
    }

    /** Shared and not to be changed: {@code values()} copies its array, which shows in graph searches. */
    static final Face[] ALL = values();

    public Face opposite() {
        return ALL[ordinal() ^ 1];
    }

    public int bit() {
        return 1 << ordinal();
    }
}
