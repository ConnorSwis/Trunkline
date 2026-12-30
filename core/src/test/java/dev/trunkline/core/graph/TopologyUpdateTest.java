package dev.trunkline.core.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.BiPredicate;
import org.junit.jupiter.api.Test;

/** Working out only what a change touched must give what working out everything gives. */
class TopologyUpdateTest {
    /** Short runs, so that the edits cross the lengths at which distances start to count. */
    private static final TopologyLimits LIMITS = new TopologyLimits(4, 8, true, 6, 10, 4, 4);
    private static final BiPredicate<NodePos, NodePos> ANY = (a, b) -> true;
    private static final NodeKind[] KINDS = { NodeKind.NIC, NodeKind.NIC, NodeKind.ROUTER, NodeKind.SWITCH,
            NodeKind.ACCESS_POINT, NodeKind.TOWER, NodeKind.TOWER_MAST, NodeKind.BACKBONE };

    private static NodePos at(int x, int y, int z) {
        return new NodePos("overworld", x, y, z);
    }

    @Test
    void randomEditsGiveTheSameNetworkAsAFullBuild() {
        for (int seed = 0; seed < 40; seed++) {
            var random = new Random(seed);
            var graph = new NetGraph();
            var current = Topology.build(graph, LIMITS, ANY);
            int partial = 0;
            for (int step = 0; step < 150; step++) {
                var changed = new HashSet<NodePos>();
                for (int edit = random.nextInt(3); edit >= 0; edit--) edit(graph, random, changed);
                var next = current.update(graph, LIMITS, ANY, changed);
                if (next == null) next = Topology.build(graph, LIMITS, ANY);
                else partial++;
                same(Topology.build(graph, LIMITS, ANY), next, "seed " + seed + " step " + step);
                current = next;
            }
            assertTrue(partial > 50, "seed " + seed + " was nearly always rebuilt whole: " + partial);
        }
    }

    private static void edit(NetGraph graph, Random random, Set<NodePos> changed) {
        var pos = at(random.nextInt(30), random.nextInt(2), random.nextInt(5));
        changed.add(pos);
        int what = random.nextInt(20);
        if (what < 9) {
            graph.remove(pos);
        } else if (what < 15) {
            graph.put(NodeSpec.cable(pos, what < 12 ? Medium.COPPER : Medium.FIBER));
        } else {
            var kind = KINDS[random.nextInt(KINDS.length)];
            graph.put(NodeSpec.device(pos, kind));
            if (kind != NodeKind.BACKBONE) return;
            // Pair it with another terminal, both ways, if there is one.
            for (var other : List.copyOf(graph.ofKind(NodeKind.BACKBONE))) {
                if (other.equals(pos)) continue;
                graph.put(NodeSpec.device(pos, NodeKind.BACKBONE, Map.of("pair", other.toString())));
                graph.put(NodeSpec.device(other, NodeKind.BACKBONE, Map.of("pair", pos.toString())));
                changed.add(other);
                break;
            }
        }
    }

    private static void same(Topology full, Topology updated, String where) {
        var ports = new ArrayList<PortRef>();
        for (var segment : full.segments()) ports.addAll(segment.members);
        var theirs = new ArrayList<PortRef>();
        for (var segment : updated.segments()) theirs.addAll(segment.members);
        assertEquals(new HashSet<>(ports), new HashSet<>(theirs), where);
        assertEquals(ports.size(), theirs.size(), where);
        assertEquals(full.segments().size(), updated.segments().size(), where);
        for (var port : ports) {
            var mine = full.segmentOf(port);
            var other = updated.segmentOf(port);
            assertNotNull(other, where + " " + port);
            assertEquals(mine.members, other.members, where + " " + port);
            assertEquals(full.linked(port), updated.linked(port), where + " " + port);
            assertEquals(full.medium(port), updated.medium(port), where + " " + port);
            for (var to : mine.members) {
                assertEquals(full.path(port, to), updated.path(port, to), where + " " + port + " " + to);
                assertEquals(full.latencyUs(port, to), updated.latencyUs(port, to), where + " " + port + " " + to);
            }
        }
    }

    @Test
    void anUpdateLeavesTheOldTopologyAsItWas() {
        var graph = new NetGraph();
        graph.put(NodeSpec.device(at(0, 0, 0), NodeKind.SWITCH));
        graph.put(NodeSpec.cable(at(1, 0, 0), Medium.COPPER));
        graph.put(NodeSpec.device(at(2, 0, 0), NodeKind.NIC));
        var before = Topology.build(graph, LIMITS);
        var near = PortRef.device(at(0, 0, 0));
        var far = PortRef.device(at(2, 0, 0));
        graph.remove(at(1, 0, 0));
        var after = before.update(graph, LIMITS, ANY, Set.of(at(1, 0, 0)));
        assertNotNull(after);
        assertEquals(2, before.segmentOf(near).members.size());
        assertTrue(before.segmentOf(near) == before.segmentOf(far));
        assertTrue(after.segmentOf(near) != after.segmentOf(far));
    }

    @Test
    void thousandsOfCablesSplitAndJoinInTheirOwnPartOnly() {
        for (int cables : new int[] { 1_000, 10_000, 100_000 }) {
            var graph = new NetGraph();
            var limits = new TopologyLimits(64, 1024, true, 6, 10, 4, 4);
            int rows = cables / 200;
            for (int row = 0; row < rows; row++) {
                graph.put(NodeSpec.device(at(0, 0, row * 2), NodeKind.SWITCH));
                for (int x = 1; x <= 200; x++) graph.put(NodeSpec.cable(at(x, 0, row * 2), Medium.FIBER));
                graph.put(NodeSpec.device(at(201, 0, row * 2), NodeKind.NIC));
            }
            var built = Topology.build(graph, limits);
            assertEquals(rows, built.segments().size());
            var near = PortRef.device(at(0, 0, 0));
            var far = PortRef.device(at(201, 0, 0));
            var untouched = built.segmentOf(PortRef.device(at(0, 0, 2)));
            graph.remove(at(100, 0, 0));
            var split = built.update(graph, limits, ANY, Set.of(at(100, 0, 0)));
            assertNotNull(split, cables + " cables");
            assertTrue(split.segmentOf(near) != split.segmentOf(far));
            assertTrue(split.segmentOf(PortRef.device(at(0, 0, 2))) == untouched, "another row was rebuilt");
            graph.put(NodeSpec.cable(at(100, 0, 0), Medium.FIBER));
            var joined = split.update(graph, limits, ANY, Set.of(at(100, 0, 0)));
            assertNotNull(joined, cables + " cables");
            assertTrue(joined.segmentOf(near) == joined.segmentOf(far));
            assertEquals(rows, joined.segments().size());
        }
    }

    @Test
    void aCutInATownOfRoutedNetworksStaysInItsOwnNetwork() {
        var graph = new NetGraph();
        var limits = new TopologyLimits(64, 1024, true, 6, 10, 4, 4);
        // Ten networks, each on the east side of its own router; the routers are cabled to each other.
        for (int row = 0; row < 10; row++) {
            graph.put(NodeSpec.device(at(0, 0, row * 2), NodeKind.ROUTER));
            if (row < 9) graph.put(NodeSpec.cable(at(0, 0, row * 2 + 1), Medium.FIBER));
            for (int x = 1; x <= 20; x++) graph.put(NodeSpec.cable(at(x, 0, row * 2), Medium.FIBER));
            graph.put(NodeSpec.device(at(21, 0, row * 2), NodeKind.NIC));
        }
        var built = Topology.build(graph, limits);
        var far = PortRef.device(at(21, 0, 0));
        var elsewhere = built.segmentOf(PortRef.device(at(21, 0, 10)));
        graph.remove(at(10, 0, 0));
        var cut = built.update(graph, limits, ANY, Set.of(at(10, 0, 0)));
        assertNotNull(cut, "one cable rebuilt the whole town");
        assertTrue(cut.segmentOf(PortRef.device(at(21, 0, 10))) == elsewhere, "another network was rebuilt");
        same(Topology.build(graph, limits), cut, "cut");
        graph.put(NodeSpec.cable(at(10, 0, 0), Medium.FIBER));
        var joined = cut.update(graph, limits, ANY, Set.of(at(10, 0, 0)));
        assertNotNull(joined);
        assertTrue(joined.segmentOf(far) != elsewhere);
        same(Topology.build(graph, limits), joined, "joined");
    }
}
