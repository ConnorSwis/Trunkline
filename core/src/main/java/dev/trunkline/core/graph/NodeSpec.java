package dev.trunkline.core.graph;

import java.util.Map;

/**
 * One block of the network. Recognised attributes: {@code ssid}, {@code channel}, {@code key}, {@code range}
 * (access point, tower), {@code pair} (backbone: the partner's {@code NodePos.toString()}), {@code owner}
 * (player UUID).
 */
public record NodeSpec(NodePos pos, NodeKind kind, Medium medium, int faceMask, Map<String, String> attributes) {
    /** The attribute of a dyed cable: the dye's name. Absent on an uncoloured one. */
    public static final String COLOUR = "colour";

    public NodeSpec {
        if (pos == null || kind == null || medium == null || attributes == null) throw new IllegalArgumentException("null");
        if ((kind == NodeKind.CABLE) != (medium != Medium.NONE)) {
            throw new IllegalArgumentException("cables, and only cables, have a medium");
        }
        faceMask &= Face.ALL_MASK;
        attributes = Map.copyOf(attributes);
    }

    public static NodeSpec device(NodePos pos, NodeKind kind) {
        return new NodeSpec(pos, kind, Medium.NONE, Face.ALL_MASK, Map.of());
    }

    public static NodeSpec device(NodePos pos, NodeKind kind, Map<String, String> attributes) {
        return new NodeSpec(pos, kind, Medium.NONE, Face.ALL_MASK, attributes);
    }

    public static NodeSpec cable(NodePos pos, Medium medium) {
        return new NodeSpec(pos, NodeKind.CABLE, medium, Face.ALL_MASK, Map.of());
    }

    public boolean open(Face face) {
        return (faceMask & face.bit()) != 0;
    }

    /**
     * Whether two cables link to each other: the same medium, and not two different colours. An uncoloured cable
     * links to every colour.
     */
    public boolean joins(NodeSpec cable) {
        if (medium != cable.medium) return false;
        var mine = attribute(COLOUR);
        var theirs = cable.attribute(COLOUR);
        return mine.isEmpty() || theirs.isEmpty() || mine.equals(theirs);
    }

    public String attribute(String key) {
        return attributes.getOrDefault(key, "");
    }
}
