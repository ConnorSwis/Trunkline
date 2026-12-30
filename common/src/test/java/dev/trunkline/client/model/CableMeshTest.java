package dev.trunkline.client.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.mod.block.CableShapes;
import java.util.List;
import java.util.Set;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

/** The quads which both loaders draw: facing outwards, on the piece's surface, within the texture. */
class CableMeshTest {
    private static CableShapes.Drawing box(Direction.Axis along) {
        var piece = new CableShapes.Piece(new AABB(6, 5, 4, 10, 8, 12), CableShapes.Skin.PATCH, along);
        return new CableShapes.Drawing(List.of(piece), List.of(), Set.of());
    }

    @Test
    void everyQuadFacesOutwardsAndStaysInItsSprite() {
        for (var along : Direction.Axis.values()) {
            var quads = CableMesh.of(box(along));
            assertEquals(6, quads.size());
            for (var quad : quads) {
                var face = quad.face();
                assertEquals(CableShapes.Skin.PATCH, quad.skin());
                // Anticlockwise seen from outside: the two first edges' cross product points along the face.
                float ax = quad.x(1) - quad.x(0), ay = quad.y(1) - quad.y(0), az = quad.z(1) - quad.z(0);
                float bx = quad.x(2) - quad.x(1), by = quad.y(2) - quad.y(1), bz = quad.z(2) - quad.z(1);
                float out = (ay * bz - az * by) * face.getStepX() + (az * bx - ax * bz) * face.getStepY()
                        + (ax * by - ay * bx) * face.getStepZ();
                assertTrue(out > 0, along + " " + face);
                for (int i = 0; i < 4; i++) {
                    assertTrue(quad.u(i) >= 0 && quad.u(i) <= 1 && quad.v(i) >= 0 && quad.v(i) <= 1,
                            along + " " + face);
                    assertTrue(quad.x(i) >= 6 / 16F && quad.x(i) <= 10 / 16F);
                    assertTrue(quad.y(i) >= 5 / 16F && quad.y(i) <= 8 / 16F);
                    assertTrue(quad.z(i) >= 4 / 16F && quad.z(i) <= 12 / 16F);
                }
            }
        }
    }

    @Test
    void theTextureRunsAlongTheCableAndIsCentredAcrossIt() {
        // A cable along Z, four pixels wide and eight long, seen from above.
        var top = CableMesh.of(box(Direction.Axis.Z)).stream()
                .filter(q -> q.face() == Direction.UP).findFirst().orElseThrow();
        for (int i = 0; i < 4; i++) {
            assertEquals(top.x(i) - 8 / 16F + 0.5F, top.u(i), 1e-6F);
            assertEquals(top.z(i) - 4 / 16F, top.v(i), 1e-6F);
        }
    }

    /** The stripes of a thick cable run on: from block to block, and round the edges from face to face. */
    @Test
    void aThickCablesPatternHasNoSeam() {
        for (var along : Direction.Axis.values()) {
            var quads = run(along);
            assertEquals(6, quads.size());
            // Where each corner of the long faces falls in the pattern, which repeats every eight pixels.
            var phases = new java.util.HashMap<String, Integer>();
            for (var quad : quads) {
                if (quad.face().getAxis() == along) {
                    assertEquals(CableShapes.Skin.COPPER_END, quad.skin());
                    continue;
                }
                for (int i = 0; i < 4; i++) {
                    float[] at = { quad.x(i), quad.y(i), quad.z(i) };
                    // Down the texture: the place along the cable, the same way for every face.
                    assertEquals(at[along.ordinal()], quad.v(i), 1e-6F, along + " " + quad.face());
                    int phase = Math.round((quad.u(i) + quad.v(i)) * 16) % 8;
                    var corner = at[0] + " " + at[1] + " " + at[2];
                    var other = phases.put(corner, phase);
                    if (other != null) assertEquals((int) other, phase, "seam at " + corner + " along " + along);
                }
            }
            // Eight corners, each shared by two long faces.
            assertEquals(8, phases.size());
        }
        // The pattern's length divides the block, so the next block carries on where this one ends.
        assertEquals(0, 16 % 8);
    }

    /** A run which reaches into a machine's block keeps its texture coordinates inside the sprite. */
    @Test
    void aRunPastTheBorderIsMeasuredFromTheNextBlocksStart() {
        for (var along : Direction.Axis.values()) {
            double[] min = { 5, 5, 5 }, max = { 11, 11, 11 };
            min[along.ordinal()] = 8;
            max[along.ordinal()] = 28;
            var piece = new CableShapes.Piece(new AABB(min[0], min[1], min[2], max[0], max[1], max[2]),
                    CableShapes.Skin.COPPER, along);
            var quads = CableMesh.of(new CableShapes.Drawing(List.of(piece), List.of(), Set.of()));
            for (var quad : quads) {
                for (int i = 0; i < 4; i++) {
                    assertTrue(quad.u(i) >= 0 && quad.u(i) <= 1 && quad.v(i) >= 0 && quad.v(i) <= 1,
                            along + " " + quad.face() + " " + quad.v(i));
                }
            }
        }
    }

    private static List<CableMesh.Quad> run(Direction.Axis along) {
        double[] min = { 5, 5, 5 }, max = { 11, 11, 11 };
        min[along.ordinal()] = 0;
        max[along.ordinal()] = 16;
        var piece = new CableShapes.Piece(new AABB(min[0], min[1], min[2], max[0], max[1], max[2]),
                CableShapes.Skin.COPPER, along);
        return CableMesh.of(new CableShapes.Drawing(List.of(piece), List.of(), Set.of()));
    }

    @Test
    void anEqualLookIsCutOnce() {
        assertSame(CableMesh.of(box(Direction.Axis.X)), CableMesh.of(box(Direction.Axis.X)));
        assertTrue(CableMesh.of(new CableShapes.Drawing(List.of(), List.of(), Set.of())).isEmpty());
    }

    @Test
    void onlyTheCablesBlockModelsAreCableModels() {
        var cable = net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trunkline", "patch_cable");
        assertTrue(CableMesh.isCableModel(cable, ""));
        assertFalse(CableMesh.isCableModel(cable, "inventory"));
        assertFalse(CableMesh.isCableModel(cable.withPath("router"), ""));
    }
}
