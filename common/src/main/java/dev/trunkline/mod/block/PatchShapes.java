package dev.trunkline.mod.block;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.graph.Wires;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * What a patch cable looks like. A piece lies flat on its side of the block: a centre and straight arms to the
 * middle of the edges it is linked over. Which arms it has is {@link Wires}' answer, the same one the network gets,
 * asked of the blocks around. All coordinates are pixels in the cable's own block; some reach just outside it.
 */
public final class PatchShapes {
    /** One arm: the direction it leaves in, how, and for a machine the body it ends at (in that block's pixels). */
    public record Arm(Direction toward, Wires.How how, AABB body) {
        /** Into the next block space: a thick cable when there is no body. */
        boolean thick() {
            return how == Wires.How.INTO && body == null;
        }
    }

    /** Half the width of a wire, and how far it stands off its surface. */
    private static final double HALF = 1, HEIGHT = 1, HAIR = 0.06;

    private PatchShapes() {
    }

    // ---- the world ----

    private static final String NOWHERE = "here";

    /** The blocks around, as the network would describe them. Each is read once. */
    public static Function<NodePos, NodeSpec> lookup(BlockGetter level) {
        var read = new HashMap<NodePos, NodeSpec>();
        return at -> {
            if (read.containsKey(at)) return read.get(at);
            var pos = new BlockPos(at.x(), at.y(), at.z());
            var spec = spec(level, pos, level.getBlockState(pos), at);
            read.put(at, spec);
            return spec;
        };
    }

    public static NodePos node(BlockPos pos) {
        return new NodePos(NOWHERE, pos.getX(), pos.getY(), pos.getZ());
    }

    private static NodeSpec spec(BlockGetter level, BlockPos pos, BlockState state, NodePos at) {
        if (!(state.getBlock() instanceof NetworkBlock block)) return null;
        var spec = block.nodeSpec(at, null);
        if (spec == null) return null;
        var attributes = new HashMap<>(spec.attributes());
        block.fromState(state, attributes);
        block.fromWorld(level, pos, state, attributes);
        int faces = spec.kind() == NodeKind.CABLE ? spec.faceMask() : block.faces(state, spec.faceMask());
        return new NodeSpec(at, spec.kind(), spec.medium(), faces, attributes);
    }

    /** The links of every wire of the cable at that place: what {@code state} is linked to there. */
    public static List<Wires.Link> links(BlockGetter level, BlockPos pos, BlockState state) {
        var at = lookup(level);
        var self = spec(level, pos, state, node(pos));
        var out = new ArrayList<Wires.Link>();
        if (self == null || self.kind() != NodeKind.CABLE) return out;
        if (!Wires.isWire(self)) return Wires.of(at, self, -1);
        for (var side : Direction.values()) {
            if (PatchCableBlock.has(state, side)) out.addAll(Wires.of(at, self, side.ordinal()));
        }
        return out;
    }

    /** The arms of each piece in the block. */
    private static Map<Direction, List<Arm>> arms(BlockGetter level, BlockPos pos, BlockState state) {
        var out = new EnumMap<Direction, List<Arm>>(Direction.class);
        for (var side : Direction.values()) {
            if (PatchCableBlock.has(state, side)) out.put(side, new ArrayList<>(4));
        }
        for (var link : links(level, pos, state)) {
            var side = Direction.from3DDataValue(link.side());
            var toward = Direction.from3DDataValue(link.toward().ordinal());
            AABB body = null;
            if (link.face() != null) {
                var other = link.other().pos();
                var there = new BlockPos(other.x(), other.y(), other.z());
                var beside = level.getBlockState(there);
                // The state may have changed since it was looked at: shapes are also asked for off the server thread.
                if (!(beside.getBlock() instanceof NetworkBlock block)) continue;
                body = block.body(beside, Direction.from3DDataValue(link.face().ordinal()));
            }
            out.get(side).add(new Arm(toward, link.how(), body));
        }
        return out;
    }

    /** The pieces of each side the patch cable lies on. */
    public static Map<Direction, List<CableShapes.Piece>> bySide(BlockGetter level, BlockPos pos, BlockState state) {
        var out = new EnumMap<Direction, List<CableShapes.Piece>>(Direction.class);
        arms(level, pos, state).forEach((side, arms) -> {
            var pieces = new ArrayList<CableShapes.Piece>();
            piece(pieces, new ArrayList<>(), side, arms);
            out.put(side, pieces);
        });
        return out;
    }

    /** Everything a patch cable is drawn from. */
    public static CableShapes.Drawing drawing(BlockGetter level, BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof PatchCableBlock)) {
            return new CableShapes.Drawing(List.of(), List.of(), Set.of());
        }
        return drawing(arms(level, pos, state));
    }

    static CableShapes.Drawing drawing(Map<Direction, List<Arm>> sides) {
        var pieces = new ArrayList<CableShapes.Piece>();
        var open = new ArrayList<AABB>();
        sides.forEach((side, arms) -> piece(pieces, open, side, arms));
        return new CableShapes.Drawing(pieces, open, Set.of());
    }

    public static List<CableShapes.Piece> pieces(BlockGetter level, BlockPos pos, BlockState state) {
        return drawing(level, pos, state).pieces();
    }

    // ---- geometry ----

    /** One piece: what it adds to the boxes, and to the rectangles which the next wire covers. */
    private static void piece(List<CableShapes.Piece> out, List<AABB> open, Direction side, List<Arm> arms) {
        var lying = side.getAxis() == Direction.Axis.X ? Direction.Axis.Z : Direction.Axis.X;
        // Into what it lies on: a plug in the middle, over whatever else the piece has.
        for (var arm : arms) {
            if (arm.how() == Wires.How.ONTO) onto(out, side, lying, arm.body());
        }
        arms = arms.stream().filter(arm -> arm.how() != Wires.How.ONTO).toList();
        if (arms.isEmpty()) {
            // A short straight length, so that a single piece is seen and can be aimed at.
            for (var way : Direction.AxisDirection.values()) {
                var toward = Direction.fromAxisAndDirection(lying, way);
                out.add(wire(side, toward, -HALF, 4, HALF, 0, HEIGHT));
            }
            return;
        }
        var ways = arms.stream().map(Arm::toward).distinct().toList();
        double centre = ways.size() > 2 ? 1.5 : HALF;
        out.add(wire(side, Direction.fromAxisAndDirection(ways.getFirst().getAxis(), Direction.AxisDirection.POSITIVE),
                -centre, centre, centre, 0, HEIGHT));
        for (var arm : arms) {
            var toward = arm.toward();
            switch (arm.how()) {
                case RUN -> {
                    out.add(wire(side, toward, HALF, 8, HALF, 0, HEIGHT));
                    open.add(end(side, toward));
                }
                case INSIDE -> out.add(wire(side, toward, HALF, 8, HALF, 0, HEIGHT));
                case OUTER -> {
                    // The two wires round an edge leave a pixel of the corner empty: the floor's or ceiling's
                    // fills it, or of two walls the north or south one's.
                    if (rank(side) > rank(toward)) {
                        out.add(wire(side, toward, HALF, 8 + HEIGHT, HALF, 0, HEIGHT));
                        open.add(box(side, toward, 8, 8 + HEIGHT, HALF, 0, 0));
                    } else {
                        out.add(wire(side, toward, HALF, 8, HALF, 0, HEIGHT));
                        open.add(end(side, toward));
                    }
                }
                case INTO -> {
                    if (arm.thick()) intoThick(out, side, toward);
                    else intoMachine(out, side, toward, arm.body());
                }
                case OVER -> over(out, side, arm.body());
                case ONTO -> throw new IllegalStateException();
            }
        }
    }

    /**
     * A plug in the middle of the piece into the machine it lies on. Where the machine's body stands back from that
     * face, a lead goes on to it.
     */
    private static void onto(List<CableShapes.Piece> out, Direction side, Direction.Axis lying, AABB body) {
        var normal = side.getAxis();
        double depth = side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? body.min(normal)
                : 16 - body.max(normal);
        var toward = Direction.fromAxisAndDirection(lying, Direction.AxisDirection.POSITIVE);
        if (depth > 1) {
            out.add(new CableShapes.Piece(box(side, toward, -HALF, HALF, HALF, -depth, 0), CableShapes.Skin.PATCH,
                    normal));
        }
        // One plug at the body; a long way back, a second where the lead leaves the wire.
        out.add(new CableShapes.Piece(box(side, toward, -1.5, 1.5, 1.5, -depth, depth > 1 ? 2 - depth : 1.75),
                CableShapes.Skin.PLUG, normal));
        if (depth > 1) {
            out.add(new CableShapes.Piece(box(side, toward, -1.5, 1.5, 1.5, 0, 1.75), CableShapes.Skin.PLUG, normal));
        }
    }

    private static int rank(Direction direction) {
        return switch (direction.getAxis()) {
            case Y -> 2;
            case Z -> 1;
            case X -> 0;
        };
    }

    /** Up from the surface to the middle of the block, where the thick cable runs, and a plug into it. */
    private static void intoThick(List<CableShapes.Piece> out, Direction side, Direction toward) {
        out.add(wire(side, toward, HALF, 4, HALF, 0, HEIGHT));
        out.add(wire(side, toward, 3, 5, HALF, 0, 9));
        out.add(wire(side, toward, 5, 8, HALF, 7, 9));
        out.add(plug(side, toward, 5.5, 7, 1.75, 6.25, 9.75));
        out.add(plug(side, toward, 7, 8, 2.5, 5.5, 10.5));
    }

    /**
     * Along the surface to the machine's body, and a plug. Where the body does not reach to where the wire runs,
     * it steps over to it just before the block's border and goes on straight.
     */
    private static void intoMachine(List<CableShapes.Piece> out, Direction side, Direction toward, AABB body) {
        var along = toward.getAxis();
        var normal = side.getAxis();
        var cross = third(along, normal);
        double depth = toward.getAxisDirection() == Direction.AxisDirection.POSITIVE ? body.min(along)
                : 16 - body.max(along);
        double end = 8 + depth;
        // The body's height above the surface the wire lies on.
        boolean positive = side.getAxisDirection() == Direction.AxisDirection.POSITIVE;
        double low = positive ? 16 - body.max(normal) : body.min(normal);
        double high = positive ? 16 - body.min(normal) : body.max(normal);
        // A device's frame stands one pixel round a body: a wire that close runs straight into it.
        double height = low <= HEIGHT ? 0 : Math.min(low + HEIGHT, (low + high - HEIGHT) / 2);
        double min = body.min(cross) + 1.5, max = body.max(cross) - 1.5;
        double middle = min > max ? (min + max) / 2 : Math.max(min, Math.min(max, 8));
        // Two wires on walls can meet inside a machine's frame. Those along X are slimmer there by another hair, so
        // that no two of their faces lie in one plane.
        double thinner = along == Direction.Axis.X ? HAIR : 0;
        if (height == 0 && middle == 8) {
            out.add(wire(side, toward, HALF, Math.min(8, end), HALF, 0, HEIGHT));
            // Past the border a hair slimmer: level with the top of a device's frame it would flicker against it.
            if (end > 8) out.add(wire(side, toward, 8, end, HALF - HAIR - thinner, 0, HEIGHT - HAIR - thinner));
        } else {
            out.add(wire(side, toward, HALF, 7, HALF, 0, HEIGHT));
            out.add(wire(side, toward, 5, 7, HALF, 0, height + HEIGHT));
            if (middle != 8) {
                double from = Math.min(8, middle) - HALF, to = Math.max(8, middle) + HALF;
                out.add(new CableShapes.Piece(between(side, toward, 5, 7, from, to, height, height + HEIGHT),
                        CableShapes.Skin.PATCH, cross));
            }
            out.add(new CableShapes.Piece(between(side, toward, 5, end, middle - HALF, middle + HALF, height,
                    height + HEIGHT), CableShapes.Skin.PATCH, along));
        }
        out.add(new CableShapes.Piece(between(side, toward, end - 1.25, end, middle - 1.5 + thinner,
                middle + 1.5 - thinner, Math.max(0, height - 0.5), height + 2 - thinner), CableShapes.Skin.PLUG, along));
    }

    private static Direction.Axis third(Direction.Axis a, Direction.Axis b) {
        for (var axis : Direction.Axis.values()) {
            if (axis != a && axis != b) return axis;
        }
        throw new IllegalArgumentException();
    }

    /** From a wall up over the top edge, against the face of the machine which stands on the supporting block. */
    private static void over(List<CableShapes.Piece> out, Direction side, AABB body) {
        var across = side.getAxis();
        // How far the machine's face stands back from the plane it shares with the supporting block.
        double depth = side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? body.min(across)
                : 16 - body.max(across);
        double middle = Math.min(body.minY + 2.5, (body.minY + body.maxY) / 2);
        out.add(wire(side, Direction.UP, HALF, 8 + middle + HEIGHT / 2, HALF, 0, HEIGHT));
        if (depth > 0) {
            out.add(wire(side, Direction.UP, 8 + middle - HEIGHT / 2, 8 + middle + HEIGHT / 2, HALF, -depth, HEIGHT));
        }
        out.add(plug(side, Direction.UP, 8 + middle - 1.25, 8 + middle + 1.25, 1.5, -depth, 1.75 - depth));
    }

    private static CableShapes.Piece wire(Direction side, Direction toward, double from, double to, double half,
            double low, double high) {
        return new CableShapes.Piece(box(side, toward, from, to, half, low, high), CableShapes.Skin.PATCH,
                toward.getAxis());
    }

    private static CableShapes.Piece plug(Direction side, Direction toward, double from, double to, double half,
            double low, double high) {
        return new CableShapes.Piece(box(side, toward, from, to, half, low, high), CableShapes.Skin.PLUG,
                toward.getAxis());
    }

    /** The end of an arm, flat on the block's border. */
    private static AABB end(Direction side, Direction toward) {
        return box(side, toward, 8, 8, HALF, 0, HEIGHT);
    }

    /**
     * A box on the surface {@code side}: from {@code from} to {@code to} pixels from the middle towards
     * {@code toward}, {@code half} to each hand, and from {@code low} to {@code high} above the surface.
     */
    private static AABB box(Direction side, Direction toward, double from, double to, double half, double low,
            double high) {
        return between(side, toward, from, to, 8 - half, 8 + half, low, high);
    }

    /** The same, from {@code left} to {@code right} across. */
    private static AABB between(Direction side, Direction toward, double from, double to, double left,
            double right, double low, double high) {
        double[] min = new double[3], max = new double[3];
        double surface = side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 16 : 0;
        for (var axis : Direction.Axis.values()) {
            double a, b;
            if (axis == toward.getAxis()) {
                a = 8 + toward.getAxisDirection().getStep() * from;
                b = 8 + toward.getAxisDirection().getStep() * to;
            } else if (axis == side.getAxis()) {
                a = surface - side.getAxisDirection().getStep() * low;
                b = surface - side.getAxisDirection().getStep() * high;
            } else {
                a = left;
                b = right;
            }
            min[axis.ordinal()] = Math.min(a, b);
            max[axis.ordinal()] = Math.max(a, b);
        }
        return new AABB(min[0], min[1], min[2], max[0], max[1], max[2]);
    }
}
