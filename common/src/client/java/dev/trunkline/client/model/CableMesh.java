package dev.trunkline.client.model;

import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.block.CableBlock;
import dev.trunkline.mod.block.CableColour;
import dev.trunkline.mod.block.CableQuads;
import dev.trunkline.mod.block.CableShapes;
import dev.trunkline.mod.block.PatchCableBlock;
import dev.trunkline.mod.block.PatchShapes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * What the cables' models get from their neighbours, ready to draw: each loader only translates these quads into
 * its own model API. Chunks are built off the client thread, so all of this may be called from several threads.
 */
public final class CableMesh {
    /**
     * One rectangle: the side it faces, whose texture it shows, and its four corners in the order the game uses,
     * anticlockwise seen from outside.
     */
    public static final class Quad {
        private final Direction face;
        private final CableShapes.Skin skin;
        private final float[] positions;
        private final float[] uvs;

        private final int colour;

        private Quad(Direction face, CableShapes.Skin skin, int colour, float[] positions, float[] uvs) {
            this.colour = colour;
            this.face = face;
            this.skin = skin;
            this.positions = positions;
            this.uvs = uvs;
        }

        public Direction face() {
            return face;
        }

        public CableShapes.Skin skin() {
            return skin;
        }

        /** The RGB the skin is tinted with, or -1. */
        public int colour() {
            return colour;
        }

        /** The corner's position, in blocks within the cable's block; a lead may reach outside it. */
        public float x(int corner) {
            return positions[corner * 3];
        }

        public float y(int corner) {
            return positions[corner * 3 + 1];
        }

        public float z(int corner) {
            return positions[corner * 3 + 2];
        }

        /** The corner's place in the skin's sprite, from 0 to 1. */
        public float u(int corner) {
            return uvs[corner * 2];
        }

        public float v(int corner) {
            return uvs[corner * 2 + 1];
        }
    }

    /** Cutting a junction into faces is slow and every rebuild of a chunk asks for it, so each look is cut once. */
    private static final Map<CableShapes.Drawing, List<Quad>> QUADS = new ConcurrentHashMap<>();
    /** How many looks are kept, here and by a loader which keeps its own translation of them. */
    public static final int MAX_LOOKS = 4096;

    private CableMesh() {
    }

    /** Whether this block state model belongs to a cable. Item models have the variant "inventory". */
    public static boolean isCableModel(ResourceLocation id, String variant) {
        return id.getNamespace().equals(TrunklineMod.ID) && !variant.equals("inventory")
                && id.getPath().endsWith("_cable");
    }

    /** The block texture of a skin, as a path in the mod's namespace. */
    public static String texture(CableShapes.Skin skin) {
        return switch (skin) {
            case COPPER -> "block/copper_cable";
            case FIBER -> "block/fiber_cable";
            case PATCH -> "block/patch_cable";
            case PLUG -> "block/cable_plug";
            case COPPER_JACKET -> "block/copper_cable_jacket";
            case FIBER_JACKET -> "block/fiber_cable_jacket";
            case PATCH_JACKET -> "block/patch_cable_jacket";
            case PLUG_JACKET -> "block/cable_plug_jacket";
            case COPPER_JOINT -> "block/copper_cable_joint";
            case FIBER_JOINT -> "block/fiber_cable_joint";
            case COPPER_COLLAR -> "block/copper_cable_collar";
            case FIBER_COLLAR -> "block/fiber_cable_collar";
            case COPPER_END -> "block/copper_cable_end";
            case FIBER_END -> "block/fiber_cable_end";
            case COPPER_JOINT_JACKET -> "block/copper_cable_joint_jacket";
            case FIBER_JOINT_JACKET -> "block/fiber_cable_joint_jacket";
            case COPPER_COLLAR_JACKET -> "block/copper_cable_collar_jacket";
            case FIBER_COLLAR_JACKET -> "block/fiber_cable_collar_jacket";
            case COPPER_STEP -> "block/copper_cable";
            case FIBER_STEP -> "block/fiber_cable";
            case COPPER_STEP_JACKET -> "block/copper_cable_jacket";
            case FIBER_STEP_JACKET -> "block/fiber_cable_jacket";
            case COPPER_END_JACKET -> "block/copper_cable_end_jacket";
            case FIBER_END_JACKET -> "block/fiber_cable_end_jacket";
        };
    }

    /** What the cable at this place draws: the whole of it, as its block state model is empty. */
    public static CableShapes.Drawing drawing(BlockGetter level, BlockPos pos, BlockState state) {
        int tint = CableColour.of(state).rgb();
        if (state.getBlock() instanceof PatchCableBlock) {
            var patch = PatchShapes.drawing(level, pos, state);
            return new CableShapes.Drawing(patch.pieces(), patch.open(), patch.joined(), tint);
        }
        var thick = CableShapes.thick(level, pos, state);
        return new CableShapes.Drawing(thick.pieces(), thick.open(), thick.joined(), tint);
    }

    /** The quads of a drawing, kept for the next cable which looks the same. */
    public static List<Quad> of(CableShapes.Drawing drawing) {
        var known = QUADS.get(drawing);
        if (known != null) return known;
        // There are few different looks in a world; the bound only stops a contrived one from holding memory.
        if (QUADS.size() >= MAX_LOOKS) QUADS.clear();
        return QUADS.computeIfAbsent(drawing, CableMesh::cut);
    }

    private static List<Quad> cut(CableShapes.Drawing drawing) {
        var out = new ArrayList<Quad>();
        for (var quad : split(CableQuads.of(drawing))) {
            var skin = skin(quad);
            out.add(corners(quad, skin, -1));
            // The jacket lies exactly over its skin, as the game's grass overlay does.
            if (drawing.tint() >= 0) out.add(corners(quad, skin.jacket(), drawing.tint()));
        }
        return List.copyOf(out);
    }

    /**
     * Cuts the rectangles of a thick cable's runs at the block's borders: a run reaches past them into a machine's
     * block, and its texture is measured along the cable from the start of each block.
     */
    private static List<CableQuads.Quad> split(List<CableQuads.Quad> quads) {
        var out = new ArrayList<CableQuads.Quad>(quads.size());
        for (var quad : quads) {
            var skin = quad.piece().skin();
            var along = quad.piece().along();
            if (!lengthwise(skin) || quad.side().getAxis() == along) {
                out.add(quad);
                continue;
            }
            double from = quad.area().min(along), to = quad.area().max(along);
            while (from < to) {
                double next = Math.min(to, (Math.floor(from / 16) + 1) * 16);
                var a = quad.area();
                var area = switch (along) {
                    case X -> new AABB(from, a.minY, a.minZ, next, a.maxY, a.maxZ);
                    case Y -> new AABB(a.minX, from, a.minZ, a.maxX, next, a.maxZ);
                    case Z -> new AABB(a.minX, a.minY, from, a.maxX, a.maxY, next);
                };
                out.add(new CableQuads.Quad(quad.side(), area, quad.piece()));
                from = next;
            }
        }
        return out;
    }

    /** Whether the skin is that of a length of thick cable, whose pattern follows its place along it. */
    private static boolean lengthwise(CableShapes.Skin skin) {
        return skin == CableShapes.Skin.COPPER || skin == CableShapes.Skin.FIBER
                || skin == CableShapes.Skin.COPPER_STEP || skin == CableShapes.Skin.FIBER_STEP;
    }

    /** The piece's skin, or for the face which a thick cable's run ends in, its cap; a step's ends are plain. */
    private static CableShapes.Skin skin(CableQuads.Quad quad) {
        var skin = quad.piece().skin();
        if (quad.side().getAxis() != quad.piece().along()) return skin;
        return switch (skin) {
            case COPPER -> CableShapes.Skin.COPPER_END;
            case FIBER -> CableShapes.Skin.FIBER_END;
            case COPPER_STEP -> CableShapes.Skin.COPPER_COLLAR;
            case FIBER_STEP -> CableShapes.Skin.FIBER_COLLAR;
            default -> skin;
        };
    }

    /** Where each of the four faces of a thick run starts across the copper texture, going round the cable. */
    private static final int[] WRAP = { 0, 6, 4, 2 };

    /**
     * Where a corner of a face of a thick run lies in its texture, in pixels. Down the texture goes the place along
     * the cable in the block, whichever way the cable was built, so that the pattern, which repeats every eight
     * pixels, runs on from block to block. Across, each face takes the strip which carries on from the face beside
     * it, six pixels further round, so that the stripes wind round the cable; fibre's line stays in the middle.
     */
    private static double[] wound(CableQuads.Quad quad, double[] corner) {
        var piece = quad.piece();
        var along = piece.along();
        var side = quad.side();
        var box = piece.box();
        var axis = Direction.get(Direction.AxisDirection.POSITIVE, along).getNormal();
        var face = along == Direction.Axis.Y ? Direction.NORTH : Direction.UP;
        int k = 0;
        while (face != side) {
            face = Direction.getNearest(cross(axis, face.getNormal()).getX(), cross(axis, face.getNormal()).getY(),
                    cross(axis, face.getNormal()).getZ());
            k++;
        }
        var way = cross(axis, side.getNormal());
        var across = Direction.getNearest(way.getX(), way.getY(), way.getZ());
        double middle = (box.min(across.getAxis()) + box.max(across.getAxis())) / 2;
        double t = 3 + (corner[across.getAxis().ordinal()] - middle) * across.getAxisDirection().getStep();
        boolean fibre = piece.skin() == CableShapes.Skin.FIBER || piece.skin() == CableShapes.Skin.FIBER_STEP;
        double u = (fibre ? 5 : WRAP[k]) + t;
        // Cut at the borders (split), so its middle says which block's length it is measured in.
        double block = Math.floor((quad.area().min(along) + quad.area().max(along)) / 32) * 16;
        return new double[] { u, corner[along.ordinal()] - block };
    }

    private static Vec3i cross(Vec3i a, Vec3i b) {
        return a.cross(b);
    }

    private static Quad corners(CableQuads.Quad quad, CableShapes.Skin skin, int colour) {
        var piece = quad.piece();
        var side = quad.side();
        AABB b = piece.box(), area = quad.area();
        double x1 = area.minX, y1 = area.minY, z1 = area.minZ, x2 = area.maxX, y2 = area.maxY, z2 = area.maxZ;
        double[][] corners = switch (side) {
            case DOWN -> new double[][] { { x1, y1, z2 }, { x1, y1, z1 }, { x2, y1, z1 }, { x2, y1, z2 } };
            case UP -> new double[][] { { x1, y2, z1 }, { x1, y2, z2 }, { x2, y2, z2 }, { x2, y2, z1 } };
            case NORTH -> new double[][] { { x2, y2, z1 }, { x2, y1, z1 }, { x1, y1, z1 }, { x1, y2, z1 } };
            case SOUTH -> new double[][] { { x1, y2, z2 }, { x1, y1, z2 }, { x2, y1, z2 }, { x2, y2, z2 } };
            case WEST -> new double[][] { { x1, y2, z1 }, { x1, y1, z1 }, { x1, y1, z2 }, { x1, y2, z2 } };
            case EAST -> new double[][] { { x2, y2, z2 }, { x2, y1, z2 }, { x2, y1, z1 }, { x2, y2, z1 } };
        };
        boolean thick = lengthwise(piece.skin());
        boolean run = thick && side.getAxis() != piece.along();
        // Otherwise the texture's V runs along the cable and U across it, centred on the stripe.
        var along = piece.along();
        var normal = side.getAxis();
        Direction.Axis u = null, v = null;
        for (var axis : Direction.Axis.values()) {
            if (axis == normal) continue;
            if (v == null && (axis == along || normal == along && u != null)) v = axis;
            else if (u == null) u = axis;
            else v = axis;
        }
        var positions = new float[12];
        var uvs = new float[8];
        for (int i = 0; i < 4; i++) {
            double[] c = corners[i];
            for (int k = 0; k < 3; k++) positions[i * 3 + k] = (float) (c[k] / 16);
            double across = c[u.ordinal()] - (b.min(u) + b.max(u)) / 2 + 8;
            // A thick cable's joints, collars and caps are centred both ways; the clamp is for floors and walls.
            double length = thick || piece.skin().ordinal() > CableShapes.Skin.PLUG_JACKET.ordinal()
                    ? c[v.ordinal()] - (b.min(v) + b.max(v)) / 2 + 8 : Math.min(16, c[v.ordinal()] - b.min(v));
            if (run) {
                var at = wound(quad, c);
                across = at[0];
                length = at[1];
            }
            uvs[i * 2] = (float) (across / 16);
            uvs[i * 2 + 1] = (float) (length / 16);
        }
        return new Quad(side, skin, colour, positions, uvs);
    }
}
