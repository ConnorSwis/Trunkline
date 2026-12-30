package dev.trunkline.mod.block;

import java.util.EnumMap;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** The outline of a device in each of its four facings, from the boxes of its model facing north (in pixels). */
public final class Shapes4 {
    private final EnumMap<Direction, VoxelShape> shapes = new EnumMap<>(Direction.class);

    public Shapes4(AABB... north) {
        for (var facing : Direction.Plane.HORIZONTAL) {
            var shape = Shapes.empty();
            for (var box : north) {
                var b = turn(box, facing);
                shape = Shapes.or(shape, Block.box(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ));
            }
            shapes.put(facing, shape);
        }
    }

    public VoxelShape get(Direction facing) {
        return shapes.get(facing);
    }

    /** A box of a north-facing model, turned as the block states turn the model. */
    public static AABB turn(AABB b, Direction facing) {
        return switch (facing) {
            case EAST -> new AABB(16 - b.maxZ, b.minY, b.minX, 16 - b.minZ, b.maxY, b.maxX);
            case SOUTH -> new AABB(16 - b.maxX, b.minY, 16 - b.maxZ, 16 - b.minX, b.maxY, 16 - b.minZ);
            case WEST -> new AABB(b.minZ, b.minY, 16 - b.maxX, b.maxZ, b.maxY, 16 - b.minX);
            default -> b;
        };
    }
}
