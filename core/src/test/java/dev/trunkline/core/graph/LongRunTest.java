package dev.trunkline.core.graph;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

/** Computers on cable runs longer than the medium's reach. */
class LongRunTest {
    private static final TopologyLimits LIMITS = new TopologyLimits(4, 8, true, 6, 10, 4, 4);

    private static NodePos at(int x, int z) {
        return new NodePos("overworld", x, 0, z);
    }

    @Test
    void aComputerWhichASwitchServesOnOneRunIsNotLinkedToComputersOnAnother() {
        var graph = new NetGraph();
        // One computer between two long runs; only the second of them, in position order, has a switch.
        NodePos both = at(0, 0), other = at(-3, 1), far = at(3, 1);
        for (int x = 1; x <= 6; x++) {
            graph.put(NodeSpec.cable(at(x, 0), Medium.COPPER));
            graph.put(NodeSpec.cable(at(-x, 0), Medium.COPPER));
        }
        graph.put(NodeSpec.device(both, NodeKind.NIC));
        graph.put(NodeSpec.device(other, NodeKind.NIC));
        graph.put(NodeSpec.device(far, NodeKind.SWITCH));
        var topology = Topology.build(graph, LIMITS);
        assertSame(topology.segmentOf(PortRef.device(far)), topology.segmentOf(PortRef.device(both)));
        assertNotSame(topology.segmentOf(PortRef.device(both)), topology.segmentOf(PortRef.device(other)));
    }

    @Test
    void computersWithoutAnyDeviceBetweenThemStillReachEachOtherWithinTheRun() {
        var graph = new NetGraph();
        for (int x = 0; x < 12; x++) graph.put(NodeSpec.cable(at(x, 0), Medium.COPPER));
        for (int x : new int[] {0, 3, 11}) graph.put(NodeSpec.device(at(x, 1), NodeKind.NIC));
        var topology = Topology.build(graph, LIMITS);
        assertSame(topology.segmentOf(PortRef.device(at(0, 1))), topology.segmentOf(PortRef.device(at(3, 1))));
        assertNotSame(topology.segmentOf(PortRef.device(at(0, 1))), topology.segmentOf(PortRef.device(at(11, 1))));
    }
}
