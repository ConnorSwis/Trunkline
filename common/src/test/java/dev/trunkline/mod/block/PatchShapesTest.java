package dev.trunkline.mod.block;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.graph.Wires;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

/** What patch cable draws: on the grid, and nothing twice. */
class PatchShapesTest {
    private static final Direction[] SIDES = Direction.values();

    /** Devices' bodies, as in {@link CableGeometryTest}. */
    private static final List<AABB> BODIES = List.of(new AABB(0, 0, 0, 16, 16, 16), new AABB(2, 0, 3, 14, 4, 13),
            new AABB(0, 0, 0, 16, 9, 16), new AABB(3, 0, 0, 13, 2.5, 15), new AABB(3, 13, 3, 13, 16, 13),
            new AABB(0, 3, 3, 3, 13, 13));

    /** A piece on {@code side} with random arms. */
    private static List<PatchShapes.Arm> arms(Random random, Direction side) {
        var out = new ArrayList<PatchShapes.Arm>();
        for (var toward : SIDES) {
            if (toward.getAxis() == side.getAxis() || random.nextBoolean()) continue;
            var body = BODIES.get(random.nextInt(BODIES.size()));
            switch (random.nextInt(5)) {
                case 0 -> out.add(new PatchShapes.Arm(toward, Wires.How.RUN, null));
                case 1 -> out.add(new PatchShapes.Arm(toward, Wires.How.OUTER, null));
                case 2 -> out.add(new PatchShapes.Arm(toward, Wires.How.INTO, null));
                case 3 -> out.add(new PatchShapes.Arm(toward, Wires.How.INTO, body));
                default -> {
                    out.add(new PatchShapes.Arm(toward, Wires.How.RUN, null));
                    if (toward == Direction.UP) out.add(new PatchShapes.Arm(toward, Wires.How.OVER, body));
                }
            }
        }
        return out;
    }

    @Test
    void oneBlockDrawsNoSurfaceTwice() {
        var random = new Random(1);
        for (int run = 0; run < 20_000; run++) {
            var sides = new EnumMap<Direction, List<PatchShapes.Arm>>(Direction.class);
            int mask = 1 + random.nextInt(63);
            for (var side : SIDES) {
                if ((mask & 1 << side.ordinal()) == 0) continue;
                var arms = arms(random, side);
                for (var other : SIDES) {
                    if (other.getAxis() != side.getAxis() && (mask & 1 << other.ordinal()) != 0) {
                        arms.add(new PatchShapes.Arm(other, Wires.How.INSIDE, null));
                    }
                }
                if (random.nextBoolean()) {
                    arms.add(new PatchShapes.Arm(side, Wires.How.ONTO, BODIES.get(random.nextInt(BODIES.size()))));
                }
                sides.put(side, arms);
            }
            var drawing = PatchShapes.drawing(sides);
            var quads = CableQuads.of(drawing);
            assertTrue(!quads.isEmpty());
            overlaps(quads, "" + sides);
        }
    }

    /** Two pieces joined along a surface, or round an edge, draw nothing twice and leave no end face in the joint. */
    @Test
    void joinedNeighboursDrawNoSurfaceTwice() {
        for (var side : SIDES) {
            for (var toward : SIDES) {
                if (toward.getAxis() == side.getAxis()) continue;
                var here = one(side, new PatchShapes.Arm(toward, Wires.How.RUN, null));
                var there = one(side, new PatchShapes.Arm(toward.getOpposite(), Wires.How.RUN, null));
                joint(here, there, toward.getStepX(), toward.getStepY(), toward.getStepZ(), side + " run " + toward);
                // Round the edge: the other piece is diagonal, on the side facing back.
                here = one(side, new PatchShapes.Arm(toward, Wires.How.OUTER, null));
                there = one(toward.getOpposite(), new PatchShapes.Arm(side.getOpposite(), Wires.How.OUTER, null));
                joint(here, there, side.getStepX() + toward.getStepX(), side.getStepY() + toward.getStepY(),
                        side.getStepZ() + toward.getStepZ(), side + " round " + toward);
            }
        }
    }

    private static CableShapes.Drawing one(Direction side, PatchShapes.Arm arm) {
        return PatchShapes.drawing(Map.of(side, List.of(arm)));
    }

    private static void joint(CableShapes.Drawing here, CableShapes.Drawing there, int x, int y, int z, String what) {
        var quads = new ArrayList<>(CableQuads.of(here));
        for (var quad : CableQuads.of(there)) {
            quads.add(new CableQuads.Quad(quad.side(), quad.area().move(x * 16, y * 16, z * 16), quad.piece()));
        }
        overlaps(quads, what);
        // The two cables touch: nothing is missing between them.
        assertTrue(here.pieces().stream().anyMatch(a -> there.pieces().stream()
                .anyMatch(b -> a.box().inflate(0.01).intersects(b.box().move(x * 16, y * 16, z * 16)))), what);
        // No face looks at another across the joint, which would be an end left drawn inside it.
        for (var a : quads) {
            for (var b : quads) {
                var axis = a.side().getAxis();
                if (b.side() != a.side().getOpposite() || a.area().min(axis) != b.area().min(axis)) continue;
                double common = 1;
                for (var other : Direction.Axis.values()) {
                    if (other != axis) {
                        common *= Math.max(0, Math.min(a.area().max(other), b.area().max(other))
                                - Math.max(a.area().min(other), b.area().min(other)));
                    }
                }
                assertEquals(0, common, 1e-6, what + " " + a.area() + " " + b.area());
            }
        }
    }

    /** The plug into what a piece lies on goes as far as the machine's body, on every side. */
    @Test
    void thePlugIntoWhatItLiesOnReachesTheBody() {
        for (var side : SIDES) {
            for (var body : BODIES) {
                var pieces = one(side, new PatchShapes.Arm(side, Wires.How.ONTO, body)).pieces();
                var axis = side.getAxis();
                boolean positive = side.getAxisDirection() == Direction.AxisDirection.POSITIVE;
                double surface = positive ? 16 + body.min(axis) : body.max(axis) - 16;
                double furthest = pieces.stream().filter(p -> p.skin() == CableShapes.Skin.PLUG)
                        .mapToDouble(p -> positive ? p.box().max(axis) : -p.box().min(axis)).max().orElseThrow();
                assertEquals(positive ? surface : -surface, furthest, side + " " + body);
                overlaps(CableQuads.of(PatchShapes.drawing(Map.of(side, List.of(
                        new PatchShapes.Arm(side, Wires.How.ONTO, body))))), side + " " + body);
            }
        }
    }

    /** A wire with nothing on the way up or off its surface stays flat on it. */
    @Test
    void wiresLieFlatOnTheirSide() {
        for (var side : SIDES) {
            for (var toward : SIDES) {
                if (toward.getAxis() == side.getAxis()) continue;
                for (var piece : one(side, new PatchShapes.Arm(toward, Wires.How.RUN, null)).pieces()) {
                    var box = piece.box();
                    var axis = side.getAxis();
                    boolean positive = side.getAxisDirection() == Direction.AxisDirection.POSITIVE;
                    assertEquals(positive ? 15 : 0, box.min(axis), side + " " + toward);
                    assertEquals(positive ? 16 : 1, box.max(axis), side + " " + toward);
                }
            }
        }
    }

    private static void overlaps(List<CableQuads.Quad> quads, String what) {
        for (int i = 0; i < quads.size(); i++) {
            var a = quads.get(i);
            var normal = a.side().getAxis();
            for (int j = i + 1; j < quads.size(); j++) {
                var b = quads.get(j);
                if (a.side() != b.side() || Math.abs(a.area().min(normal) - b.area().min(normal)) > 0.04) continue;
                boolean common = true;
                for (var axis : Direction.Axis.values()) {
                    if (axis != normal) {
                        common &= Math.min(a.area().max(axis), b.area().max(axis))
                                - Math.max(a.area().min(axis), b.area().min(axis)) > 1e-6;
                    }
                }
                assertTrue(!common, what + " " + a.side() + " " + a.area() + " " + b.area());
            }
        }
    }
}
