package dev.trunkline.core.graph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Every cable and device, independent of loaded chunks. Not thread safe on its own: the engine guards it.
 */
public final class NetGraph {
    private record Chunk(String dim, int x, int z) {
    }

    private final TreeMap<NodePos, NodeSpec> nodes = new TreeMap<>();
    /** The same entries, for the many lookups of the topology searches. */
    private final HashMap<NodePos, NodeSpec> byPosition = new HashMap<>();
    private final Map<Chunk, Set<NodePos>> chunks = new HashMap<>();
    /** Positions of each kind of device; cables are not listed, there are too many of them to need it. */
    private final Map<NodeKind, TreeSet<NodePos>> kinds = new EnumMap<>(NodeKind.class);
    private long version;

    private static Chunk chunkOf(NodePos pos) {
        return new Chunk(pos.dim(), pos.x() >> 4, pos.z() >> 4);
    }

    /** Adds or replaces a node. Returns whether anything changed. */
    public boolean put(NodeSpec spec) {
        var old = nodes.put(spec.pos(), spec);
        if (spec.equals(old)) return false;
        byPosition.put(spec.pos(), spec);
        if (old != null && old.kind() != spec.kind()) unlist(old);
        if (spec.kind() != NodeKind.CABLE) kinds.computeIfAbsent(spec.kind(), k -> new TreeSet<>()).add(spec.pos());
        chunks.computeIfAbsent(chunkOf(spec.pos()), c -> new LinkedHashSet<>()).add(spec.pos());
        version++;
        return true;
    }

    public NodeSpec remove(NodePos pos) {
        var old = nodes.remove(pos);
        if (old != null) {
            byPosition.remove(pos);
            unlist(old);
            var chunk = chunks.get(chunkOf(pos));
            chunk.remove(pos);
            if (chunk.isEmpty()) chunks.remove(chunkOf(pos));
            version++;
        }
        return old;
    }

    private void unlist(NodeSpec old) {
        var listed = kinds.get(old.kind());
        if (listed != null) listed.remove(old.pos());
    }

    /** The positions of every device of one kind, in order; not for cables. A view which follows the graph. */
    public NavigableSet<NodePos> ofKind(NodeKind kind) {
        if (kind == NodeKind.CABLE) throw new IllegalArgumentException("cables are not listed");
        var listed = kinds.get(kind);
        return listed == null ? Collections.emptyNavigableSet() : Collections.unmodifiableNavigableSet(listed);
    }

    public NodeSpec get(NodePos pos) {
        return byPosition.get(pos);
    }

    /** All nodes in position order. */
    public Collection<NodeSpec> nodes() {
        return nodes.values();
    }

    public int size() {
        return nodes.size();
    }

    public List<NodeSpec> nodesInChunk(String dim, int cx, int cz) {
        var out = new ArrayList<NodeSpec>();
        for (var pos : chunks.getOrDefault(new Chunk(dim, cx, cz), Set.of())) out.add(nodes.get(pos));
        return out;
    }

    public long version() {
        return version;
    }
}
