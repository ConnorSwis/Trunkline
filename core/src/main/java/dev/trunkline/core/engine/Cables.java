package dev.trunkline.core.engine;

import dev.trunkline.core.graph.Face;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.graph.Wires;
import dev.trunkline.core.persist.Tree;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Who placed which cable, and which cables that protects: a cable is protected while it is joined, through cables,
 * to a protected device of the same owner. Nothing is worked out until somebody acts on a cable; the walk is then
 * remembered for every cable it passed, until the network changes. A cable with no owner is free for all. Engine
 * lock held.
 */
final class Cables {
    /** The most cables one walk passes. */
    static final int MAX_WALK = 32_768;

    /** One wire of a cable block, as {@link Wires} knows it: {@code side} is -1 for a thick cable. */
    record Strand(NodePos pos, int side) {
    }

    private final NetEngine engine;
    /** Owner of each cable block space; one instance of each owner's text. */
    private final Map<NodePos, String> owners = new HashMap<>();
    private final Map<String, String> names = new HashMap<>();
    /** The owners of the protected devices each walked strand is joined to. */
    private final Map<Strand, Set<String>> known = new HashMap<>();
    private long knownAt = -1;
    /** The saved form, until an owner changes. */
    private List<Tree> saved;

    Cables(NetEngine engine) {
        this.engine = engine;
    }

    String owner(NodePos pos) {
        return owners.getOrDefault(pos, "");
    }

    /** An empty owner removes the record. */
    boolean set(NodePos pos, String owner) {
        var before = owner.isEmpty() ? owners.remove(pos)
                : owners.put(pos, names.computeIfAbsent(owner, o -> o));
        if (owner(pos).equals(before == null ? "" : before)) return false;
        saved = null;
        return true;
    }

    int size() {
        return owners.size();
    }

    static List<Strand> strands(NodeSpec cable) {
        if (!Wires.isWire(cable)) return List.of(new Strand(cable.pos(), -1));
        var out = new ArrayList<Strand>(1);
        int sides = Wires.sides(cable);
        for (int side = 0; side < 6; side++) {
            if ((sides & 1 << side) != 0) out.add(new Strand(cable.pos(), side));
        }
        return out;
    }

    private static boolean keeps(NodeSpec device) {
        return device.attribute("keep").equals("true") || device.attribute("managed").equals("true");
    }

    /** The owners of the protected devices this strand is joined to through cables. */
    Set<String> guardians(Strand start) {
        var graph = engine.graph;
        if (knownAt != graph.version()) {
            known.clear();
            knownAt = graph.version();
        }
        var found = known.get(start);
        if (found != null) return found;
        var owners = new HashSet<String>();
        var seen = new HashSet<Strand>();
        var queue = new ArrayDeque<Strand>();
        seen.add(start);
        queue.add(start);
        boolean whole = true;
        while (!queue.isEmpty()) {
            var at = queue.poll();
            var spec = graph.get(at.pos);
            if (spec == null) continue;
            for (var link : Wires.of(graph::get, spec, at.side)) {
                var other = link.other();
                if (other.kind() != NodeKind.CABLE) {
                    if (keeps(other) && !other.attribute("owner").isEmpty()) owners.add(other.attribute("owner"));
                    continue;
                }
                var next = new Strand(other.pos(), link.otherSide());
                if (seen.contains(next)) continue;
                if (seen.size() >= MAX_WALK) {
                    whole = false;
                } else {
                    seen.add(next);
                    queue.add(next);
                }
            }
        }
        // A walk which was cut short answers only for where it began.
        if (whole) seen.forEach(strand -> known.put(strand, owners));
        else known.put(start, owners);
        return owners;
    }

    /** The owner for whom the strand is protected, or "". */
    String protectedFor(Strand strand) {
        var owner = owner(strand.pos);
        return !owner.isEmpty() && guardians(strand).contains(owner) ? owner : "";
    }

    /** The same for any wire of the block, or "". */
    String protectedFor(NodePos pos) {
        var spec = engine.graph.get(pos);
        if (spec == null || spec.kind() != NodeKind.CABLE || owner(pos).isEmpty()) return "";
        for (var strand : strands(spec)) {
            var owner = protectedFor(strand);
            if (!owner.isEmpty()) return owner;
        }
        return "";
    }

    /**
     * The owner of a protected cable which {@code next}, put in place of what is there now, would newly join and
     * which {@code player} is not; "" for none. A home router may always be joined, so it joins anything.
     */
    String joins(NodeSpec next, String player) {
        // A mast carries no cable.
        if (next.kind() == NodeKind.TOWER_MAST
                || next.kind() == NodeKind.ROUTER && next.attribute("role").equals("home")) {
            return "";
        }
        var graph = engine.graph;
        var old = graph.get(next.pos());
        Function<NodePos, NodeSpec> after = at -> at.equals(next.pos()) ? next : graph.get(at);
        if (next.kind() != NodeKind.CABLE) {
            var before = new HashSet<Strand>();
            if (old != null && old.kind() != NodeKind.CABLE) before.addAll(cablesOf(Wires.machine(graph::get, old)));
            for (var strand : cablesOf(Wires.machine(after, next))) {
                if (before.contains(strand)) continue;
                var owner = protectedFor(strand);
                if (!owner.isEmpty() && !owner.equals(player)) return owner;
            }
            return "";
        }
        boolean cable = old != null && old.kind() == NodeKind.CABLE;
        // Into a block space which holds somebody's protected wire nothing of anybody else's goes.
        if (cable && !old.equals(next)) {
            var owner = protectedFor(next.pos());
            if (!owner.isEmpty() && !owner.equals(player)) return owner;
        }
        var had = cable ? strands(old) : List.<Strand>of();
        for (var strand : strands(next)) {
            var before = had.contains(strand)
                    ? new HashSet<>(cablesOf(Wires.of(graph::get, old, strand.side))) : Set.<Strand>of();
            for (var target : cablesOf(Wires.of(after, next, strand.side))) {
                if (target.pos.equals(next.pos()) || before.contains(target)) continue;
                var owner = protectedFor(target);
                if (!owner.isEmpty() && !owner.equals(player)) return owner;
            }
        }
        return "";
    }

    private static List<Strand> cablesOf(List<Wires.Link> links) {
        var out = new ArrayList<Strand>(links.size());
        for (var link : links) {
            if (link.other().kind() == NodeKind.CABLE) out.add(new Strand(link.other().pos(), link.otherSide()));
        }
        return out;
    }

    // ---- saving ----

    /** For each owner and dimension, eight bytes a cable. */
    List<Tree> save() {
        if (saved != null) return saved;
        var groups = new TreeMap<String, TreeSet<NodePos>>();
        owners.forEach((pos, owner) -> groups.computeIfAbsent(owner + "\n" + pos.dim(), k -> new TreeSet<>()).add(pos));
        var out = new ArrayList<Tree>(groups.size());
        groups.forEach((key, positions) -> {
            var bytes = ByteBuffer.allocate(positions.size() * 8);
            for (var pos : positions) {
                bytes.putLong((pos.x() & 0x3FFFFFFL) << 38 | (pos.z() & 0x3FFFFFFL) << 12 | pos.y() & 0xFFFL);
            }
            var split = key.indexOf('\n');
            out.add(new Tree().put("owner", key.substring(0, split)).put("dim", key.substring(split + 1))
                    .put("at", bytes.array()));
        });
        saved = out;
        return out;
    }

    void load(List<Tree> trees) {
        for (var tree : trees) {
            var owner = tree.getString("owner");
            var dim = tree.getString("dim");
            var bytes = ByteBuffer.wrap(tree.getBytes("at"));
            while (bytes.remaining() >= 8) {
                long at = bytes.getLong();
                set(new NodePos(dim, (int) (at >> 38), (int) (at << 52 >> 52), (int) (at << 26 >> 38)), owner);
            }
        }
    }

    /** Records who placed the cable at {@code pos}; "" for nobody, which leaves it free for all. */
    public void setCableOwner(NodePos pos, String owner) {
        engine.run(() -> {
            if (engine.cables.set(pos, owner == null ? "" : owner) && !engine.taps.running.isEmpty()) engine.derived.invalidate(Derived.Reason.CABLE);
        });
    }

    /** Who placed the cable, or "". */
    public String cableOwner(NodePos pos) {
        return engine.locked(() -> engine.cables.owner(pos));
    }

    /** The owner for whom any wire in this block is protected, or "". */
    public String cableProtected(NodePos pos) {
        return engine.locked(() -> engine.cables.protectedFor(pos));
    }

    /** As {@link #cableProtected}, for the piece of a patch cable on one side; -1 for a thick cable. */
    public String cableProtected(NodePos pos, int side) {
        return engine.locked(() -> {
            var spec = engine.graph.get(pos);
            return spec == null || spec.kind() != NodeKind.CABLE ? ""
                    : engine.cables.protectedFor(new Cables.Strand(pos, side));
        });
    }

    /**
     * The owner of a protected cable which this block, placed or changed by {@code player}, would newly be joined
     * to, or "" if there is none. A home router may always be joined.
     */
    public String cableForeign(NodeSpec next, String player) {
        return engine.locked(() -> engine.cables.joins(next, player));
    }

    /**
     * The owner of the protected tower which the mast or tower at {@code pos} belongs to, "" for a protected tower
     * with none, null where there is no protected tower. Walks down the masts, so only when somebody acts.
     */
    public String protectedTower(NodePos pos) {
        return engine.locked(() -> {
            var at = engine.graph.get(pos);
            for (var below = pos; at != null && at.kind() == NodeKind.TOWER_MAST;) {
                below = below.offset(Face.DOWN);
                at = engine.graph.get(below);
            }
            return at != null && at.kind() == NodeKind.TOWER && engine.removalProtected(at.pos())
                    ? at.attribute("owner") : null;
        });
    }
}
