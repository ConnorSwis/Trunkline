package dev.trunkline.core.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * What a cable is linked to: the one rule which both the network and what is drawn follow.
 *
 * <p>A patch cable is a copper cable which says on which sides of its block space it lies ({@link #SIDES}); each
 * piece is a wire of its own and links only along surfaces (cables contract, section 2). Every other cable is one
 * wire which fills its block and links through all six faces.
 */
public final class Wires {
    /** The attribute of a patch cable: the {@link Face#bit bits} of the sides its pieces lie on, as a number. */
    public static final String SIDES = "sides";
    /** The bits of the directions in which a patch cable has a full block beside it: no wire goes round there. */
    public static final String FULL = "full";

    /** How a link leaves a cable. */
    public enum How {
        /** Along the same surface into the next block space. */
        RUN,
        /** Inside one block space, to the piece on an adjoining side. */
        INSIDE,
        /** Round an outer edge of the supporting block. */
        OUTER,
        /** Into the machine or thick cable in the next block space. */
        INTO,
        /** Up over the top edge into a machine standing on the supporting block. */
        OVER,
        /** Straight into the machine the piece lies on. */
        ONTO
    }

    /**
     * One link. {@code side} is the side of the piece it starts at (-1: the cable or device is not a patch cable),
     * {@code toward} the direction it leaves in, {@code otherSide} the piece it reaches (-1 for anything but a
     * patch cable) and {@code face} the face of the other device which it enters (null for a cable).
     */
    public record Link(int side, Face toward, How how, NodeSpec other, int otherSide, Face face) {
    }

    private Wires() {
    }

    public static boolean isWire(NodeSpec spec) {
        return spec != null && spec.kind() == NodeKind.CABLE && spec.attributes().containsKey(SIDES);
    }

    public static int sides(NodeSpec spec) {
        return mask(spec, SIDES);
    }

    private static int mask(NodeSpec spec, String key) {
        var text = spec.attribute(key);
        if (text.isEmpty()) return 0;
        try {
            return Integer.parseInt(text) & Face.ALL_MASK;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static boolean has(NodeSpec spec, Face side) {
        return (sides(spec) & side.bit()) != 0;
    }

    private static boolean full(NodeSpec spec, Face face) {
        return (mask(spec, FULL) & face.bit()) != 0;
    }

    /** Whether two faces are at right angles: two faces of one axis follow each other in the enum. */
    private static boolean across(Face a, Face b) {
        return a.ordinal() / 2 != b.ordinal() / 2;
    }

    private static boolean machine(NodeSpec spec) {
        return spec != null && spec.kind() != NodeKind.CABLE && spec.kind() != NodeKind.TOWER_MAST;
    }

    /** The links of one wire: the piece on {@code side} of a patch cable, or with -1 any other cable. */
    public static List<Link> of(Function<NodePos, NodeSpec> at, NodeSpec cable, int side) {
        var out = new ArrayList<Link>(4);
        if (side < 0) thick(at, cable, out);
        else piece(at, cable, Face.ALL[side], out);
        return out;
    }

    /** A thick cable: every face, to whatever takes a connection there. */
    private static void thick(Function<NodePos, NodeSpec> at, NodeSpec cable, List<Link> out) {
        for (var face : Face.ALL) {
            if (!cable.open(face)) continue;
            var other = at.apply(cable.pos().offset(face));
            if (other == null || !Topology.connects(other, face.opposite())) continue;
            if (isWire(other)) {
                if (!cable.joins(other)) continue;
                for (var theirs : Face.ALL) {
                    if (across(theirs, face) && has(other, theirs)) {
                        out.add(new Link(-1, face, How.INTO, other, theirs.ordinal(), null));
                    }
                }
            } else if (other.kind() == NodeKind.CABLE) {
                if (cable.joins(other)) out.add(new Link(-1, face, How.RUN, other, -1, null));
            } else if (machine(other)) {
                out.add(new Link(-1, face, How.INTO, other, -1, face.opposite()));
            }
        }
    }

    private static void piece(Function<NodePos, NodeSpec> at, NodeSpec wire, Face side, List<Link> out) {
        int s = side.ordinal();
        for (var toward : Face.ALL) {
            if (!across(side, toward)) continue;
            var next = at.apply(wire.pos().offset(toward));
            var back = toward.opposite();
            boolean same = isWire(next) && has(next, side);
            if (same) {
                if (wire.joins(next)) out.add(new Link(s, toward, How.RUN, next, s, null));
            } else if (next != null && !isWire(next) && next.kind() == NodeKind.CABLE) {
                if (wire.joins(next) && next.open(back)) out.add(new Link(s, toward, How.INTO, next, -1, null));
            } else if (machine(next) && Topology.connects(next, back)) {
                out.add(new Link(s, toward, How.INTO, next, -1, back));
            }
            // Round the outer edge of the supporting block. A piece in the space at the corner which either end
            // would run onto takes the wire instead, and both ends judge that space alike.
            if (!(isWire(next) && (has(next, side) || has(next, back))) && !full(wire, toward)) {
                var round = at.apply(wire.pos().offset(side).offset(toward));
                if (isWire(round) && has(round, back) && wire.joins(round) && !full(round, side.opposite())) {
                    out.add(new Link(s, toward, How.OUTER, round, back.ordinal(), null));
                }
            }
            if (toward == Face.UP && !same && !full(wire, Face.UP)) {
                var machine = at.apply(wire.pos().offset(Face.UP).offset(side));
                if (machine(machine) && Topology.connects(machine, side.opposite())) {
                    out.add(new Link(s, toward, How.OVER, machine, -1, side.opposite()));
                }
            }
        }
        var under = at.apply(wire.pos().offset(side));
        if (machine(under) && Topology.connects(under, side.opposite())) {
            out.add(new Link(s, side, How.ONTO, under, -1, side.opposite()));
        }
        for (var other : Face.ALL) {
            if (across(side, other) && has(wire, other)) {
                out.add(new Link(s, other, How.INSIDE, wire, other.ordinal(), null));
            }
        }
    }

    /**
     * What a machine is linked to: {@code toward} is the face of the machine itself, {@code otherSide} the piece of a
     * patch cable and {@code face} the face of a machine directly beside it.
     */
    public static List<Link> machine(Function<NodePos, NodeSpec> at, NodeSpec device) {
        var out = new ArrayList<Link>(6);
        for (var face : Face.ALL) {
            if (!Topology.connects(device, face)) continue;
            var other = at.apply(device.pos().offset(face));
            if (isWire(other)) {
                for (var side : Face.ALL) {
                    if (across(side, face) && has(other, side)) {
                        out.add(new Link(-1, face, How.INTO, other, side.ordinal(), null));
                    }
                }
                // A piece lying on this very face.
                var lying = face.opposite();
                if (has(other, lying)) out.add(new Link(-1, face, How.ONTO, other, lying.ordinal(), null));
            } else if (other != null && other.kind() != NodeKind.TOWER_MAST
                    && Topology.connects(other, face.opposite())) {
                out.add(new Link(-1, face, How.INTO, other, -1,
                        other.kind() == NodeKind.CABLE ? null : face.opposite()));
            }
            // A wire on the wall below, which comes up over the edge of the block this machine stands on.
            if (across(face, Face.UP)) {
                var side = face.opposite();
                var below = at.apply(device.pos().offset(face).offset(Face.DOWN));
                if (isWire(below) && has(below, side) && !full(below, Face.UP)
                        && !(isWire(other) && has(other, side))) {
                    out.add(new Link(-1, face, How.OVER, below, side.ordinal(), null));
                }
            }
        }
        return out;
    }
}
