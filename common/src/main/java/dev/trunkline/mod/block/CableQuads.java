package dev.trunkline.mod.block;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;

/**
 * The visible surface of a cable's boxes: the faces of their union, cut so that no two lie over one another and
 * none is inside another box. This is what keeps cables from flickering.
 */
public final class CableQuads {
    /** A rectangle (a box with no thickness along the side's axis), and the piece whose texture it shows. */
    public record Quad(Direction side, AABB area, CableShapes.Piece piece) {
    }

    private static final int EMPTY = -1;

    private CableQuads() {
    }

    public static List<Quad> of(List<CableShapes.Piece> pieces) {
        return of(new CableShapes.Drawing(pieces, List.of(), Set.of()));
    }

    public static List<Quad> of(CableShapes.Drawing drawing) {
        var out = new ArrayList<Quad>();
        if (drawing.pieces().isEmpty()) return out;
        // Plugs first: where boxes share room, the first one gives the texture.
        var pieces = new ArrayList<>(drawing.pieces());
        pieces.sort((a, b) -> Boolean.compare(a.skin() != CableShapes.Skin.PLUG, b.skin() != CableShapes.Skin.PLUG));
        double[][] lines = new double[3][];
        for (var axis : Direction.Axis.values()) {
            var set = new TreeSet<Double>();
            for (var piece : pieces) {
                set.add(piece.box().min(axis));
                set.add(piece.box().max(axis));
            }
            // The borders, so that no cell lies across one.
            set.add(0.0);
            set.add(16.0);
            for (var box : drawing.open()) {
                set.add(box.min(axis));
                set.add(box.max(axis));
            }
            lines[axis.ordinal()] = set.stream().mapToDouble(Double::doubleValue).toArray();
        }
        int[] size = { lines[0].length - 1, lines[1].length - 1, lines[2].length - 1 };
        var cells = new int[size[0] * size[1] * size[2]];
        Arrays.fill(cells, EMPTY);
        for (int i = 0; i < pieces.size(); i++) fill(cells, size, lines, pieces.get(i).box(), i);
        // Past a joined side the neighbouring cable draws.
        for (var side : drawing.joined()) {
            var axis = side.getAxis();
            int n = axis.ordinal(), border = side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 16 : 0;
            for (int i = 0; i < cells.length; i++) {
                int[] at = { i % size[0], i / size[0] % size[1], i / size[0] / size[1] };
                if (border == 16 ? lines[n][at[n]] >= 16 : lines[n][at[n] + 1] <= 0) cells[i] = EMPTY;
            }
        }

        for (var side : Direction.values()) {
            int n = side.getAxis().ordinal(), u = (n + 1) % 3, v = (n + 2) % 3;
            int step = side.getAxisDirection().getStep();
            var mask = new int[size[u] * size[v]];
            for (int layer = 0; layer < size[n]; layer++) {
                double plane = lines[n][step > 0 ? layer + 1 : layer];
                int[] at = new int[3];
                for (int j = 0; j < size[v]; j++) {
                    for (int i = 0; i < size[u]; i++) {
                        at[n] = layer;
                        at[u] = i;
                        at[v] = j;
                        int owner = cells[index(size, at)];
                        if (owner >= 0 && layer + step >= 0 && layer + step < size[n]) {
                            at[n] = layer + step;
                            if (cells[index(size, at)] != EMPTY) owner = EMPTY;
                        }
                        if (owner >= 0 && covered(drawing.open(), n, plane, u, (lines[u][i] + lines[u][i + 1]) / 2,
                                v, (lines[v][j] + lines[v][j + 1]) / 2)) {
                            owner = EMPTY;
                        }
                        mask[j * size[u] + i] = owner;
                    }
                }
                // Neighbouring cells of one piece become one rectangle.
                for (int j = 0; j < size[v]; j++) {
                    for (int i = 0; i < size[u]; i++) {
                        int owner = mask[j * size[u] + i];
                        if (owner < 0) continue;
                        int w = 1, h = 1;
                        while (i + w < size[u] && mask[j * size[u] + i + w] == owner) w++;
                        grow:
                        while (j + h < size[v]) {
                            for (int k = 0; k < w; k++) if (mask[(j + h) * size[u] + i + k] != owner) break grow;
                            h++;
                        }
                        for (int y = 0; y < h; y++) Arrays.fill(mask, (j + y) * size[u] + i, (j + y) * size[u] + i + w, EMPTY);
                        double[] min = new double[3], max = new double[3];
                        min[n] = max[n] = plane;
                        min[u] = lines[u][i];
                        max[u] = lines[u][i + w];
                        min[v] = lines[v][j];
                        max[v] = lines[v][j + h];
                        out.add(new Quad(side, new AABB(min[0], min[1], min[2], max[0], max[1], max[2]),
                                pieces.get(owner)));
                    }
                }
            }
        }
        return out;
    }

    private static int index(int[] size, int[] at) {
        return (at[2] * size[1] + at[1]) * size[0] + at[0];
    }

    /** Marks the cells inside the box which no earlier box has taken. */
    private static void fill(int[] cells, int[] size, double[][] lines, AABB box, int value) {
        int[] from = { Arrays.binarySearch(lines[0], box.minX), Arrays.binarySearch(lines[1], box.minY),
                Arrays.binarySearch(lines[2], box.minZ) };
        int[] to = { Arrays.binarySearch(lines[0], box.maxX), Arrays.binarySearch(lines[1], box.maxY),
                Arrays.binarySearch(lines[2], box.maxZ) };
        for (int z = from[2]; z < to[2]; z++) {
            for (int y = from[1]; y < to[1]; y++) {
                for (int x = from[0]; x < to[0]; x++) {
                    int i = (z * size[1] + y) * size[0] + x;
                    if (cells[i] == EMPTY) cells[i] = value;
                }
            }
        }
    }

    private static boolean covered(List<AABB> open, int n, double plane, int u, double a, int v, double b) {
        var axes = Direction.Axis.values();
        for (var box : open) {
            if (box.min(axes[n]) == plane && box.max(axes[n]) == plane && a > box.min(axes[u]) && a < box.max(axes[u])
                    && b > box.min(axes[v]) && b < box.max(axes[v])) {
                return true;
            }
        }
        return false;
    }
}
