package dev.trunkline.core.graph;

/** An attachment point: a router face (0..5), or a whole device (face -1). */
public record PortRef(NodePos pos, int face) implements Comparable<PortRef> {
    public static PortRef device(NodePos pos) {
        return new PortRef(pos, -1);
    }

    @Override
    public int compareTo(PortRef o) {
        int c = pos.compareTo(o.pos);
        return c != 0 ? c : Integer.compare(face, o.face);
    }
}
