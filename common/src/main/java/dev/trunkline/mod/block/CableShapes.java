package dev.trunkline.mod.block;

import dev.trunkline.core.graph.Medium;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * What thick cables draw, which depends on their neighbours ({@link PatchShapes} draws patch cable).
 * All coordinates are pixels in the cable's own block; a lead may reach into the block beside it.
 */
public final class CableShapes {
    public static final AABB BLOCK = new AABB(0, 0, 0, 16, 16, 16);

    /** Which texture a piece has. */
    public enum Skin {
        COPPER, FIBER, PATCH, PLUG,
        /** The greyscale jacket drawn over each of the above, tinted with a dyed cable's colour. */
        COPPER_JACKET, FIBER_JACKET, PATCH_JACKET, PLUG_JACKET,
        /**
         * A thick cable's joint box, the collar it ends in at a machine, the cap of a loose end, and the length
         * with which it steps down or aside to a low machine.
         */
        COPPER_JOINT, FIBER_JOINT, COPPER_COLLAR, FIBER_COLLAR, COPPER_END, FIBER_END, COPPER_STEP, FIBER_STEP,
        COPPER_JOINT_JACKET, FIBER_JOINT_JACKET, COPPER_COLLAR_JACKET, FIBER_COLLAR_JACKET, COPPER_END_JACKET,
        FIBER_END_JACKET, COPPER_STEP_JACKET, FIBER_STEP_JACKET;

        public Skin jacket() {
            return valueOf(name() + "_JACKET");
        }
    }

    /** A box, and the axis along which its cable runs (for the texture). */
    public record Piece(AABB box, Skin skin, Direction.Axis along) {
    }

    /**
     * What {@link CableQuads} draws: the pieces, the rectangles on the block's borders left undrawn because the
     * next cable covers them, and the sides past which the next cable does the drawing.
     */
    public record Drawing(List<Piece> pieces, List<AABB> open, Set<Direction> joined, int tint) {
        /** Of an uncoloured cable. */
        public Drawing(List<Piece> pieces, List<AABB> open, Set<Direction> joined) {
            this(pieces, open, joined, -1);
        }
    }

    private CableShapes() {
    }

    // ---- thick cables ----

    /** Half the width of a thick cable, of its joint box, and of the collar it ends in at a machine. */
    private static final double HALF = 3, JOINT = 3.5, COLLAR = 4;

    /**
     * Everything a copper or fibre cable is drawn from: its runs to the next cable or machine at full thickness, a
     * joint box where it turns or branches, a step where it goes down or aside to a low machine, and a collar against the
     * body of each machine. The ends against the
     * next cable of its kind are left open, so that the two read as one piece.
     */
    public static Drawing thick(BlockGetter level, BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof CableBlock cable)) return new Drawing(List.of(), List.of(), Set.of());
        var links = new EnumMap<Direction, AABB>(Direction.class);
        var cables = EnumSet.noneOf(Direction.class);
        var patches = EnumSet.noneOf(Direction.class);
        for (var direction : Direction.values()) {
            var neighbour = level.getBlockState(pos.relative(direction));
            var block = neighbour.getBlock();
            if (!CableBlock.connects(state, neighbour, direction)) continue;
            if (block instanceof CableBlock) cables.add(direction);
            else if (block instanceof PatchCableBlock) patches.add(direction);
            else links.put(direction, ((NetworkBlock) block).body(neighbour, direction.getOpposite()));
        }
        return thick(cable.medium() == Medium.FIBER ? Skin.FIBER : Skin.COPPER, cables, patches, links);
    }

    static Drawing thick(Skin skin, Set<Direction> cables, Set<Direction> patches, Map<Direction, AABB> devices) {
        var out = new ArrayList<Piece>();
        var open = new ArrayList<AABB>();
        var sides = EnumSet.noneOf(Direction.class);
        sides.addAll(cables);
        sides.addAll(patches);
        sides.addAll(devices.keySet());
        var axes = EnumSet.noneOf(Direction.Axis.class);
        for (var side : sides) axes.add(side.getAxis());
        boolean bent = false;
        for (var device : devices.entrySet()) {
            var port = port(device.getValue(), device.getKey().getAxis());
            for (var axis : Direction.Axis.values()) {
                if (axis != device.getKey().getAxis() && port[axis.ordinal()] != 8) bent = true;
            }
        }
        double[] centre = { 8, 8, 8 };
        // A turn or a branch of the run has a joint box, and so has a lone piece. A step to a low machine stands
        // where the middle would be.
        if (sides.isEmpty() || axes.size() > 1) {
            out.add(new Piece(cube(centre, JOINT), skin == Skin.FIBER ? Skin.FIBER_JOINT : Skin.COPPER_JOINT,
                    Direction.Axis.Y));
        } else if (!bent) {
            out.add(new Piece(cube(centre, HALF), skin, axes.iterator().next()));
        }
        // The joint box comes first and so gives the texture where the runs enter it.
        out.addAll(plugs(skin, devices));
        var arms = EnumSet.noneOf(Direction.class);
        arms.addAll(cables);
        arms.addAll(patches);
        for (var side : arms) {
            var border = centre.clone();
            border[side.getAxis().ordinal()] = face(side);
            out.add(segment(centre, border, skin));
            // Only the same cable carries on past the border; before a patch cable the end stays capped.
            if (cables.contains(side)) open.add(end(side, centre, HALF));
        }
        return new Drawing(out, open, Set.of());
    }

    /** What a thick cable draws towards each of the machines it is linked to. */
    public static List<Piece> plugs(BlockGetter level, BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof CableBlock cable)) return List.of();
        var devices = new EnumMap<Direction, AABB>(Direction.class);
        for (var direction : Direction.values()) {
            var neighbour = level.getBlockState(pos.relative(direction));
            var block = neighbour.getBlock();
            if (block instanceof CableBlock || block instanceof PatchCableBlock
                    || !CableBlock.connects(state, neighbour, direction)) {
                continue;
            }
            devices.put(direction, ((NetworkBlock) block).body(neighbour, direction.getOpposite()));
        }
        return plugs(cable.medium() == Medium.FIBER ? Skin.FIBER : Skin.COPPER, devices);
    }

    /**
     * The same towards machines with these bodies (in their own blocks): collars first, then the
     * steps, then the runs, which is the order in which their textures win.
     */
    static List<Piece> plugs(Skin skin, Map<Direction, AABB> devices) {
        boolean fibre = skin == Skin.FIBER;
        var collars = new ArrayList<Piece>();
        var steps = new ArrayList<Piece>();
        var runs = new ArrayList<Piece>();
        for (var device : devices.entrySet()) {
            var direction = device.getKey();
            var axis = direction.getAxis();
            int n = axis.ordinal();
            var body = device.getValue();
            double sign = direction.getAxisDirection().getStep();
            // How far the machine's body stands back from the border.
            double depth = sign > 0 ? body.min(axis) : 16 - body.max(axis);
            var port = port(body, axis);
            double surface = face(direction) + sign * depth;
            port[n] = surface;
            double[] point = { 8, 8, 8 };
            // Down or towards the wall first, in the cable's own block, then straight into the machine.
            for (var other : new Direction.Axis[] { Direction.Axis.Y, Direction.Axis.X, Direction.Axis.Z }) {
                int k = other.ordinal();
                if (other == axis || point[k] == port[k]) continue;
                var next = point.clone();
                next[k] = port[k];
                // One length from corner to corner, filling both.
                var step = segment(point, next, fibre ? Skin.FIBER_STEP : Skin.COPPER_STEP);
                var box = step.box().inflate(k == 0 ? HALF : 0, k == 1 ? HALF : 0, k == 2 ? HALF : 0);
                steps.add(new Piece(box.intersect(BLOCK), step.skin(), step.along()));
                point = next;
            }
            var target = point.clone();
            target[n] = surface;
            runs.add(segment(point, target, skin));
            double[] min = new double[3], max = new double[3];
            for (int k = 0; k < 3; k++) {
                min[k] = k == n ? Math.min(surface, surface - sign) : Math.max(0, target[k] - COLLAR);
                max[k] = k == n ? Math.max(surface, surface - sign) : Math.min(16, target[k] + COLLAR);
            }
            collars.add(new Piece(new AABB(min[0], min[1], min[2], max[0], max[1], max[2]),
                    fibre ? Skin.FIBER_COLLAR : Skin.COPPER_COLLAR, axis));
        }
        collars.addAll(steps);
        collars.addAll(runs);
        return collars;
    }

    /**
     * Where on a machine's body a thick cable arrives, across the axis it comes along: in the middle where the body
     * is wide enough, else resting on the floor, wall or ceiling the low body lies on.
     */
    private static double[] port(AABB body, Direction.Axis along) {
        double[] out = { 8, 8, 8 };
        for (var axis : Direction.Axis.values()) {
            if (axis == along) continue;
            double min = body.min(axis), max = body.max(axis);
            out[axis.ordinal()] = max - min >= 2 * HALF ? Math.max(min + HALF, Math.min(max - HALF, 8))
                    : min <= 0 ? HALF : max >= 16 ? 16 - HALF : Math.max(HALF, Math.min(16 - HALF, (min + max) / 2));
        }
        return out;
    }

    /** A full thickness run between two points which differ along one axis. */
    private static Piece segment(double[] a, double[] b, Skin skin) {
        var axis = a[0] != b[0] ? Direction.Axis.X : a[1] != b[1] ? Direction.Axis.Y : Direction.Axis.Z;
        double[] min = new double[3], max = new double[3];
        for (int k = 0; k < 3; k++) {
            double half = k == axis.ordinal() ? 0 : HALF;
            min[k] = Math.min(a[k], b[k]) - half;
            max[k] = Math.max(a[k], b[k]) + half;
        }
        return new Piece(new AABB(min[0], min[1], min[2], max[0], max[1], max[2]), skin, axis);
    }

    // ---- geometry ----

    private static double face(Direction direction) {
        return direction.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 16 : 0;
    }

    private static AABB cube(double[] c, double half) {
        return new AABB(c[0] - half, c[1] - half, c[2] - half, c[0] + half, c[1] + half, c[2] + half);
    }

    /** The square of that half width around the point, flat on the block's border on that side. */
    private static AABB end(Direction direction, double[] at, double half) {
        double[] min = new double[3], max = new double[3];
        for (int k = 0; k < 3; k++) {
            boolean normal = k == direction.getAxis().ordinal();
            min[k] = normal ? face(direction) : at[k] - half;
            max[k] = normal ? face(direction) : at[k] + half;
        }
        return new AABB(min[0], min[1], min[2], max[0], max[1], max[2]);
    }
}
