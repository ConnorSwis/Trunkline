package dev.trunkline.mod.block;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

/** Nothing of what a cable draws can flicker: no surface is drawn twice. */
class CableGeometryTest {
    private static final Direction[] SIDES = Direction.values();

    /** Devices' bodies: a full cube, a telephone, the tower's cabinet, a fax, access points on three sides. */
    private static final List<AABB> BODIES = List.of(new AABB(0, 0, 0, 16, 16, 16), new AABB(2, 0, 3, 14, 4, 13),
            new AABB(0, 0, 0, 16, 9, 16), new AABB(1, 0, 2, 15, 5, 15), new AABB(3, 0, 0, 13, 2.5, 15), new AABB(3, 0, 3, 13, 3, 13),
            new AABB(3, 13, 3, 13, 16, 13), new AABB(0, 3, 3, 3, 13, 13));

    @Test
    void thickPlugsAndLeadsDrawNoSurfaceTwice() {
        var random = new Random(2);
        for (int links = 0; links < 64; links++) {
            for (int i = 0; i < 300; i++) {
                var devices = new EnumMap<Direction, AABB>(Direction.class);
                for (var side : SIDES) {
                    if ((links & 1 << side.ordinal()) != 0) devices.put(side, BODIES.get(random.nextInt(BODIES.size())));
                }
                var pieces = CableShapes.plugs(CableShapes.Skin.COPPER, devices);
                check(new CableShapes.Drawing(pieces, List.of(), java.util.Set.of()), devices.toString());
            }
        }
    }

    @Test
    void wholeThickCablesDrawNoSurfaceTwice() {
        var random = new Random(4);
        for (int i = 0; i < 6000; i++) {
            var cables = java.util.EnumSet.noneOf(Direction.class);
            var patches = java.util.EnumSet.noneOf(Direction.class);
            var devices = new EnumMap<Direction, AABB>(Direction.class);
            for (var side : SIDES) {
                switch (random.nextInt(4)) {
                    case 1 -> cables.add(side);
                    case 2 -> patches.add(side);
                    case 3 -> devices.put(side, BODIES.get(random.nextInt(BODIES.size())));
                    default -> { }
                }
            }
            var drawing = CableShapes.thick(CableShapes.Skin.FIBER, cables, patches, devices);
            check(drawing, cables + " " + patches + " " + devices);
        }
    }

    /** Beside a machine the cable keeps its full thickness up to the body, and ends there in a collar. */
    @Test
    void aMachineIsReachedAtFullThickness() {
        for (var body : BODIES) {
            for (var side : SIDES) {
                var pieces = CableShapes.plugs(CableShapes.Skin.COPPER, Map.of(side, body));
                var what = body + " " + side;
                for (var piece : pieces) {
                    for (var axis : Direction.Axis.values()) {
                        if (axis != piece.along()) assertTrue(piece.box().max(axis) - piece.box().min(axis) >= 6, what);
                    }
                }
                var collar = pieces.stream().filter(p -> p.skin() == CableShapes.Skin.COPPER_COLLAR).findFirst()
                        .orElseThrow().box();
                var axis = side.getAxis();
                boolean positive = side.getAxisDirection() == Direction.AxisDirection.POSITIVE;
                double surface = positive ? 16 + body.min(axis) : body.max(axis) - 16;
                assertTrue((positive ? collar.max(axis) : collar.min(axis)) == surface, what + " " + collar);
            }
        }
    }

    /**
     * Leads of two cables reaching into one device from two of its sides, as around a desk. A second cable above
     * the device is left out: two cables cannot see each other, and their leads can cross there.
     */
    @Test
    void twoCablesAtOneDeviceDrawNoSurfaceTwice() {
        for (var body : BODIES) {
            for (var a : SIDES) {
                for (var b : SIDES) {
                    if (a.compareTo(b) >= 0 || a.getAxis() == Direction.Axis.Y || b.getAxis() == Direction.Axis.Y) continue;
                    for (var x : at(a, body)) {
                        for (var y : at(b, body)) {
                            var quads = new ArrayList<CableQuads.Quad>();
                            for (var quad : x) quads.add(move(quad, a));
                            for (var quad : y) quads.add(move(quad, b));
                            overlaps(quads, body + " from " + a + " and " + b);
                        }
                    }
                }
            }
        }
    }

    /** What the cables that can stand on that side of a device draw towards it. */
    private static List<List<CableQuads.Quad>> at(Direction side, AABB body) {
        var out = new ArrayList<List<CableQuads.Quad>>();
        var towards = side.getOpposite();
        out.add(CableQuads.of(CableShapes.plugs(CableShapes.Skin.FIBER, Map.of(towards, body))));
        for (var face : SIDES) {
            if (face.getAxis() == towards.getAxis()) continue;
            var arm = new PatchShapes.Arm(towards, dev.trunkline.core.graph.Wires.How.INTO, body);
            out.add(CableQuads.of(PatchShapes.drawing(Map.of(face, List.of(arm)))));
        }
        return out;
    }

    private static CableQuads.Quad move(CableQuads.Quad quad, Direction side) {
        return new CableQuads.Quad(quad.side(),
                quad.area().move(side.getStepX() * 16, side.getStepY() * 16, side.getStepZ() * 16), quad.piece());
    }

    private static void check(CableShapes.Drawing drawing, String what) {
        var quads = CableQuads.of(drawing);
        assertTrue(drawing.pieces().isEmpty() == quads.isEmpty(), what);
        overlaps(quads, what);
        // No face lies inside another piece.
        for (var quad : quads) {
            var side = quad.side();
            var at = quad.area().getCenter().add(side.getStepX() * 1e-4, side.getStepY() * 1e-4, side.getStepZ() * 1e-4);
            for (var piece : drawing.pieces()) {
                boolean past = drawing.joined().stream().anyMatch(j -> at.get(j.getAxis())
                        * j.getAxisDirection().getStep() > (j.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 16 : 0));
                if (!past && piece.box().contains(at)) fail("face inside a piece: " + what + " " + side + " " + quad.area());
            }
        }
    }

    /** No two faces of one direction lie in one plane with area in common. */
    private static void overlaps(List<CableQuads.Quad> quads, String what) {
        for (int i = 0; i < quads.size(); i++) {
            var a = quads.get(i);
            var normal = a.side().getAxis();
            for (int j = i + 1; j < quads.size(); j++) {
                var b = quads.get(j);
                // Closer than the plugs' offset of 0.05 pixels counts as one plane.
                if (a.side() != b.side() || Math.abs(a.area().min(normal) - b.area().min(normal)) > 0.04) continue;
                boolean common = true;
                for (var axis : Direction.Axis.values()) {
                    if (axis != normal) {
                        common &= Math.min(a.area().max(axis), b.area().max(axis))
                                - Math.max(a.area().min(axis), b.area().min(axis)) > 1e-6;
                    }
                }
                if (common) fail("coplanar faces overlap: " + what + " " + a.side() + " " + a.area() + " " + b.area());
            }
        }
    }
}
