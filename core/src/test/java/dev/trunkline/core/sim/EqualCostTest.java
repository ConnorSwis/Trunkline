package dev.trunkline.core.sim;

import static dev.trunkline.core.sim.Sim.at;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.trunkline.core.graph.Face;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import org.junit.jupiter.api.Test;

/** Two ways of the same cost: the one through the router first in position order is taken. */
class EqualCostTest {
    private final Sim sim = new Sim();

    private void line(int fromX, int fromZ, int toX, int toZ) {
        for (int x = fromX; x <= toX; x++) {
            for (int z = fromZ; z <= toZ; z++) sim.engine.put(dev.trunkline.core.graph.NodeSpec.cable(at(x, 0, z), Medium.COPPER));
        }
    }

    private String gateway(NodePos router, NodePos toward, Face face) {
        var prefix = sim.engine.router(toward).ports().get(face.ordinal()).config().address().canonical();
        return sim.engine.router(router).routes().stream().filter(r -> r.prefix().equals(prefix)).findFirst()
                .map(r -> r.gateway().toString()).orElse("none");
    }

    private String address(NodePos router, Face face) {
        return sim.engine.router(router).ports().get(face.ordinal()).config().address().address().toString();
    }

    @Test
    void theSameOneOfTwoEqualWaysIsAlwaysUsed() {
        // A square of routers: from the first to the last there is a way through each of the other two.
        NodePos a = at(0, 0, 0), b = at(10, 0, 0), c = at(0, 0, 10), d = at(10, 0, 10);
        for (var router : new NodePos[] { a, b, c, d }) sim.device(NodeKind.ROUTER, router.x(), router.y(), router.z());
        line(1, 0, 9, 0);
        line(0, 1, 0, 9);
        line(10, 1, 10, 9);
        line(1, 10, 9, 10);
        line(11, 10, 12, 10);
        sim.device(NodeKind.SWITCH, 13, 0, 10);
        sim.tick(10);
        boolean byB = b.compareTo(c) < 0;
        var expected = byB ? address(b, Face.WEST) : address(c, Face.NORTH);
        assertEquals(expected, gateway(a, d, Face.EAST));
        // Worked out again after a change, it is the same.
        sim.device(NodeKind.SWITCH, -1, 0, 0);
        sim.tick(10);
        assertEquals(expected, gateway(a, d, Face.EAST));
    }
}
