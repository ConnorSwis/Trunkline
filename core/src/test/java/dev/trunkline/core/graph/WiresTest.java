package dev.trunkline.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.BiPredicate;
import org.junit.jupiter.api.Test;

/** The links of patch cable, and that the partial rebuild agrees with the full one on layouts which have it. */
class WiresTest {
    private static final TopologyLimits LIMITS = new TopologyLimits(5, 8, true, 6, 10, 4, 4);
    private static final BiPredicate<NodePos, NodePos> ANY = (a, b) -> true;
    private static final NodePos HERE = at(5, 5, 5);

    private final NetGraph graph = new NetGraph();

    private static NodePos at(int x, int y, int z) {
        return new NodePos("overworld", x, y, z);
    }

    private static NodeSpec patch(NodePos pos, int full, Face... sides) {
        int mask = 0;
        for (var side : sides) mask |= side.bit();
        return patch(pos, full, mask, "");
    }

    private static NodeSpec patch(NodePos pos, int full, int mask, String colour) {
        var attributes = new HashMap<String, String>();
        attributes.put(Wires.SIDES, Integer.toString(mask));
        if (full != 0) attributes.put(Wires.FULL, Integer.toString(full));
        if (!colour.isEmpty()) attributes.put(NodeSpec.COLOUR, colour);
        return new NodeSpec(pos, NodeKind.CABLE, Medium.COPPER, Face.ALL_MASK, attributes);
    }

    private static NodePos from(NodePos pos, Face... steps) {
        for (var step : steps) pos = pos.offset(step);
        return pos;
    }

    private static boolean across(Face a, Face b) {
        return a.ordinal() / 2 != b.ordinal() / 2;
    }

    /** Whether the two devices share a network. */
    private boolean joined(NodePos a, NodePos b) {
        var built = Topology.build(graph, LIMITS);
        return built.segmentOf(PortRef.device(a)) == built.segmentOf(PortRef.device(b));
    }

    private Set<Wires.How> hows(NodePos pos, Face side) {
        var out = new HashSet<Wires.How>();
        for (var link : Wires.of(graph::get, graph.get(pos), side.ordinal())) out.add(link.how());
        return out;
    }

    private void clear() {
        for (var spec : List.copyOf(graph.nodes())) graph.remove(spec.pos());
    }

    @Test
    void alongTheSameSideOnly() {
        for (var side : Face.values()) {
            for (var toward : Face.values()) {
                if (!across(side, toward)) continue;
                for (var other : Face.values()) {
                    clear();
                    graph.put(patch(HERE, 0, side));
                    graph.put(patch(HERE.offset(toward), 0, other));
                    var links = Wires.of(graph::get, graph.get(HERE), side.ordinal());
                    assertEquals(other == side ? 1 : 0, links.size(), side + " " + toward + " " + other);
                }
            }
        }
    }

    @Test
    void insideOneBlockAdjoiningSidesAreJoinedAndOppositeOnesAreTwoWires() {
        for (var a : Face.values()) {
            for (var b : Face.values()) {
                if (a == b) continue;
                clear();
                graph.put(patch(HERE, 0, a, b));
                var links = Wires.of(graph::get, graph.get(HERE), a.ordinal());
                assertEquals(across(a, b) ? 1 : 0, links.size(), a + " " + b);
            }
        }
        // A floor wire running east and west between two machines, a ceiling wire north and south between two
        // others, crossing in one block space.
        clear();
        graph.put(patch(HERE, 0, Face.DOWN, Face.UP));
        for (var toward : List.of(Face.EAST, Face.WEST, Face.NORTH, Face.SOUTH)) {
            graph.put(patch(from(HERE, toward), 0, toward.ordinal() >= 4 ? Face.DOWN : Face.UP));
            graph.put(NodeSpec.device(from(HERE, toward, toward), NodeKind.SWITCH));
        }
        var east = from(HERE, Face.EAST, Face.EAST);
        var north = from(HERE, Face.NORTH, Face.NORTH);
        assertTrue(joined(east, from(HERE, Face.WEST, Face.WEST)));
        assertTrue(joined(north, from(HERE, Face.SOUTH, Face.SOUTH)));
        assertFalse(joined(east, north));
        // A piece on a wall of that block joins floor and ceiling.
        graph.put(patch(HERE, 0, Face.DOWN, Face.UP, Face.EAST));
        assertTrue(joined(east, north));
    }

    @Test
    void roundAnOuterEdgeUnlessTheCornerIsAFullBlockOrTakenByAWire() {
        for (var side : Face.values()) {
            for (var toward : Face.values()) {
                if (!across(side, toward)) continue;
                clear();
                var far = from(HERE, side, toward);
                graph.put(patch(HERE, 0, side));
                graph.put(patch(far, 0, toward.opposite()));
                var what = side + " " + toward;
                assertEquals(Set.of(Wires.How.OUTER), hows(HERE, side), what);
                assertEquals(Set.of(Wires.How.OUTER), hows(far, toward.opposite()), what);
                graph.put(patch(HERE, toward.bit(), side));
                assertEquals(Set.of(), hows(HERE, side), what + " full corner");
                assertEquals(Set.of(), hows(far, toward.opposite()), what + " full corner, from the far end");
                graph.put(patch(HERE, 0, side));
                graph.put(patch(HERE.offset(toward), 0, side));
                assertEquals(Set.of(Wires.How.RUN), hows(HERE, side), what + " rule 1 first");
                assertEquals(Set.of(), hows(far, toward.opposite()), what + " rule 1 first, from the far end");
            }
        }
    }

    @Test
    void intoWhatIsOnTheSameSurfaceAndTheMachineItLiesOn() {
        for (var side : Face.values()) {
            for (var toward : Face.values()) {
                for (var other : List.of(NodeSpec.device(HERE.offset(toward), NodeKind.NIC),
                        NodeSpec.cable(HERE.offset(toward), Medium.COPPER),
                        NodeSpec.cable(HERE.offset(toward), Medium.FIBER))) {
                    clear();
                    graph.put(patch(HERE, 0, side));
                    graph.put(other);
                    // Beside it: any machine or copper. Under it: a machine, never a cable.
                    boolean reached = across(side, toward) ? other.medium() != Medium.FIBER
                            : toward == side && other.kind() != NodeKind.CABLE;
                    int want = reached ? 1 : 0;
                    var what = side + " " + toward + " " + other.kind() + " " + other.medium();
                    assertEquals(want, Wires.of(graph::get, graph.get(HERE), side.ordinal()).size(), what);
                    var back = other.kind() == NodeKind.CABLE ? Wires.of(graph::get, other, -1)
                            : Wires.machine(graph::get, other);
                    assertEquals(want, back.size(), what + " from the other end");
                }
            }
        }
    }

    @Test
    void ontoTheMachineAPieceLiesOnUnlessThatFaceTakesNoCable() {
        for (var side : Face.values()) {
            clear();
            var pos = HERE.offset(side);
            graph.put(NodeSpec.device(pos, NodeKind.NIC));
            graph.put(patch(HERE, 0, side));
            assertEquals(Set.of(Wires.How.ONTO), hows(HERE, side), "" + side);
            var back = Wires.machine(graph::get, graph.get(pos));
            assertEquals(1, back.size(), "" + side);
            assertEquals(side.opposite(), back.getFirst().toward(), "" + side);
            assertEquals(side.ordinal(), back.getFirst().otherSide(), "" + side);
            // The same machine with that one face closed: neither end links.
            graph.put(new NodeSpec(pos, NodeKind.NIC, Medium.NONE, Face.ALL_MASK & ~side.opposite().bit(),
                    Map.of()));
            assertEquals(Set.of(), hows(HERE, side), "a closed face " + side);
            assertTrue(Wires.machine(graph::get, graph.get(pos)).isEmpty(), "a closed face " + side);
        }
    }

    @Test
    void placingAndTakingAwayAPieceOnAMachineRebuildsOnlyTruly() {
        var random = new Random(11);
        for (var side : Face.values()) {
            clear();
            var far = from(HERE, side);
            graph.put(NodeSpec.device(far, NodeKind.SWITCH));
            for (var toward : Face.values()) {
                if (!across(side, toward)) continue;
                graph.put(NodeSpec.device(from(HERE, toward), NodeKind.SWITCH));
            }
            var current = Topology.build(graph, LIMITS, ANY);
            for (int step = 0; step < 6; step++) {
                if (step % 2 == 0) graph.put(patch(HERE, 0, side));
                else graph.remove(HERE);
                var next = current.update(graph, LIMITS, ANY, Set.of(HERE));
                if (next == null) next = Topology.build(graph, LIMITS, ANY);
                same(Topology.build(graph, LIMITS, ANY), next, side + " " + step);
                assertEquals(step % 2 == 0, next.segmentOf(PortRef.device(far))
                        .members.size() > 1, side + " " + step);
                current = next;
            }
        }
    }

    @Test
    void upOverTheTopEdgeIntoAMachineOnTheSupportingBlock() {
        for (var side : List.of(Face.NORTH, Face.SOUTH, Face.EAST, Face.WEST)) {
            clear();
            var machine = NodeSpec.device(from(HERE, Face.UP, side), NodeKind.NIC);
            graph.put(patch(HERE, 0, side));
            graph.put(machine);
            assertEquals(Set.of(Wires.How.OVER), hows(HERE, side), "" + side);
            var back = Wires.machine(graph::get, machine);
            assertEquals(1, back.size(), "" + side);
            assertEquals(side.opposite(), back.getFirst().toward(), "" + side);
            graph.put(patch(HERE, Face.UP.bit(), side));
            assertEquals(Set.of(), hows(HERE, side), "a full block above " + side);
            assertTrue(Wires.machine(graph::get, machine).isEmpty(), "a full block above " + side);
            graph.put(patch(HERE, 0, side));
            graph.put(patch(HERE.offset(Face.UP), 0, side));
            assertEquals(Set.of(Wires.How.RUN), hows(HERE, side), "the wire goes on instead " + side);
            // The wire above lies on the machine now, so it is that one which is plugged in.
            assertEquals(List.of(Wires.How.ONTO), Wires.machine(graph::get, machine).stream().map(Wires.Link::how)
                    .toList(), "the wire goes on instead " + side);
        }
        // Only upwards: a machine below the edge or beside it is not reached.
        clear();
        graph.put(patch(HERE, 0, Face.EAST));
        graph.put(NodeSpec.device(from(HERE, Face.DOWN, Face.EAST), NodeKind.NIC));
        graph.put(NodeSpec.device(from(HERE, Face.NORTH, Face.EAST), NodeKind.NIC));
        assertEquals(Set.of(), hows(HERE, Face.EAST));
    }

    @Test
    void differentColoursDoNotJoin() {
        graph.put(patch(HERE, 0, Face.DOWN.bit(), "red"));
        graph.put(patch(HERE.offset(Face.EAST), 0, Face.DOWN.bit(), "blue"));
        assertEquals(Set.of(), hows(HERE, Face.DOWN));
        graph.put(patch(HERE.offset(Face.EAST), 0, Face.DOWN.bit(), ""));
        assertEquals(Set.of(Wires.How.RUN), hows(HERE, Face.DOWN));
    }

    /** A patch cable from before says nothing about sides until its chunk is loaded: it stays whole, and linked. */
    @Test
    void aCableFromBeforeKeepsItsLinksUntilItIsLookedAt() {
        graph.put(NodeSpec.device(from(HERE, Face.WEST), NodeKind.SWITCH));
        graph.put(NodeSpec.cable(HERE, Medium.COPPER));
        graph.put(NodeSpec.cable(HERE.offset(Face.UP), Medium.COPPER));
        graph.put(NodeSpec.device(from(HERE, Face.UP, Face.EAST), NodeKind.NIC));
        assertTrue(joined(from(HERE, Face.WEST), from(HERE, Face.UP, Face.EAST)));
    }

    // ---- random layouts ----

    private static final NodeKind[] KINDS = { NodeKind.NIC, NodeKind.NIC, NodeKind.ROUTER, NodeKind.SWITCH,
            NodeKind.ACCESS_POINT, NodeKind.TOWER, NodeKind.TAP };

    private static void edit(NetGraph graph, Random random, Set<NodePos> changed) {
        var pos = at(random.nextInt(9), random.nextInt(3), random.nextInt(4));
        changed.add(pos);
        int what = random.nextInt(24);
        if (what < 6) {
            graph.remove(pos);
        } else if (what < 17) {
            // Mostly one or two pieces and few full neighbours, so that wires get long.
            int mask = 0;
            for (int i = random.nextInt(3); i >= 0; i--) mask |= 1 << random.nextInt(6);
            int full = random.nextInt(4) == 0 ? 1 << random.nextInt(6) : 0;
            graph.put(patch(pos, full, mask, random.nextInt(8) == 0 ? "red" : ""));
        } else if (what < 19) {
            graph.put(NodeSpec.cable(pos, what < 18 ? Medium.COPPER : Medium.FIBER));
        } else {
            graph.put(NodeSpec.device(pos, KINDS[random.nextInt(KINDS.length)]));
        }
    }

    @Test
    void everyLinkOfARandomLayoutIsKnownToBothEnds() {
        var random = new Random(7);
        int links = 0;
        var seen = new HashSet<Wires.How>();
        for (int layout = 0; layout < 300; layout++) {
            var random9 = new NetGraph();
            for (int i = 0; i < 80; i++) edit(random9, random, new HashSet<>());
            var from = new HashMap<String, Integer>();
            var to = new HashMap<String, Integer>();
            for (var spec : random9.nodes()) {
                List<Wires.Link> list = new ArrayList<>();
                if (spec.kind() != NodeKind.CABLE) list.addAll(Wires.machine(random9::get, spec));
                else if (!Wires.isWire(spec)) list.addAll(Wires.of(random9::get, spec, -1));
                else {
                    for (int side = 0; side < 6; side++) {
                        if ((Wires.sides(spec) & 1 << side) != 0) list.addAll(Wires.of(random9::get, spec, side));
                    }
                }
                for (var link : list) {
                    links++;
                    seen.add(link.how());
                    int mine = spec.kind() == NodeKind.CABLE ? link.side() : -1;
                    var here = spec.pos() + "/" + mine;
                    var there = link.other().pos() + "/" + link.otherSide();
                    from.merge(here + " " + there, 1, Integer::sum);
                    to.merge(there + " " + here, 1, Integer::sum);
                }
            }
            assertEquals(from.keySet(), to.keySet(), "layout " + layout);
        }
        assertTrue(links > 1000, "" + links);
        assertEquals(Set.of(Wires.How.values()), seen);
    }

    @Test
    void randomEditsGiveTheSameNetworkAsAFullBuild() {
        int joinedPairs = 0;
        for (int seed = 0; seed < 60; seed++) {
            var random = new Random(seed);
            var live = new NetGraph();
            for (int i = 0; i < 60; i++) edit(live, random, new HashSet<>());
            var current = Topology.build(live, LIMITS, ANY);
            for (int step = 0; step < 200; step++) {
                var changed = new HashSet<NodePos>();
                for (int edit = random.nextInt(3); edit >= 0; edit--) edit(live, random, changed);
                var next = current.update(live, LIMITS, ANY, changed);
                if (next == null) next = Topology.build(live, LIMITS, ANY);
                joinedPairs += same(Topology.build(live, LIMITS, ANY), next, "seed " + seed + " step " + step);
                current = next;
            }
        }
        assertTrue(joinedPairs > 10_000, "the layouts joined little: " + joinedPairs);
    }

    private static int same(Topology full, Topology updated, String where) {
        var ports = new ArrayList<PortRef>();
        for (var segment : full.segments()) ports.addAll(segment.members);
        var theirs = new ArrayList<PortRef>();
        for (var segment : updated.segments()) theirs.addAll(segment.members);
        assertEquals(new HashSet<>(ports), new HashSet<>(theirs), where);
        assertEquals(ports.size(), theirs.size(), where);
        assertEquals(full.segments().size(), updated.segments().size(), where);
        int pairs = 0;
        for (var port : ports) {
            var mine = full.segmentOf(port);
            var other = updated.segmentOf(port);
            assertNotNull(other, where + " " + port);
            assertEquals(mine.members, other.members, where + " " + port);
            assertEquals(full.linked(port), updated.linked(port), where + " " + port);
            assertEquals(full.medium(port), updated.medium(port), where + " " + port);
            for (var to : mine.members) {
                pairs++;
                var path = full.path(port, to);
                assertEquals(path, updated.path(port, to), where + " " + port + " " + to);
                for (int i = 1; i < path.size(); i++) {
                    assertEquals(full.edge(path.get(i - 1), path.get(i)), updated.edge(path.get(i - 1), path.get(i)),
                            where + " " + port + " " + to);
                }
                assertEquals(full.latencyUs(port, to), updated.latencyUs(port, to), where + " " + port + " " + to);
            }
        }
        return pairs - ports.size();
    }
}
