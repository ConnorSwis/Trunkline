package dev.trunkline.core.graph;

public record NodePos(String dim, int x, int y, int z) implements Comparable<NodePos> {
    public NodePos {
        if (dim == null) throw new IllegalArgumentException("dim");
    }

    @Override
    public int hashCode() {
        return ((x * 31 + z) * 31 + y) * 31 + dim.hashCode();
    }

    public NodePos offset(Face face) {
        return new NodePos(dim, x + face.dx, y + face.dy, z + face.dz);
    }

    public double distance(NodePos other) {
        if (!dim.equals(other.dim)) return Double.POSITIVE_INFINITY;
        double dx = x - other.x, dy = y - other.y, dz = z - other.z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    @Override
    public int compareTo(NodePos o) {
        int c = dim.compareTo(o.dim);
        if (c == 0) c = Integer.compare(x, o.x);
        if (c == 0) c = Integer.compare(y, o.y);
        return c != 0 ? c : Integer.compare(z, o.z);
    }

    @Override
    public String toString() {
        return dim + "," + x + "," + y + "," + z;
    }

    public static NodePos parse(String text) {
        var parts = text.split(",");
        if (parts.length != 4) throw new IllegalArgumentException("invalid position");
        return new NodePos(parts[0], Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
    }
}
