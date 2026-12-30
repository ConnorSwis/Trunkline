package dev.trunkline.mod.block;

import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * The outlines of the network devices, from the boxes of their models facing north (in pixels), and where their
 * bodies are, which cables reach for. A type without an outline fills its block; one which does may still have a
 * body set back from a side, where its model has a socket or a recessed front for the cable to reach into.
 */
final class DeviceShapes {
    private record Shape(Shapes4 outline, AABB body) {
    }

    // Full blocks. The body is where a cable ends: on the panels, which lie 1 px inside the frame, and deeper inside
    // the sockets and the lens.
    private static final Shape NIC = recessed(box(1, 0, 1, 15, 15, 15));
    private static final Shape HARDWARE = recessed(box(0, 0, 1, 16, 15, 16));
    private static final Shape REGISTRY = recessed(box(0, 0, 1, 16, 15, 16));
    private static final Shape RACK = recessed(box(0, 0, 1, 16, 15, 16));
    private static final Shape BACKBONE = recessed(box(0, 0, 3, 16, 15, 16));
    private static final Shape TAP = recessed(box(0, 0, 1, 16, 16, 16));

    private DeviceShapes() {
    }

    private static AABB box(double x0, double y0, double z0, double x1, double y1, double z1) {
        return new AABB(x0, y0, z0, x1, y1, z1);
    }

    private static Shape recessed(AABB body) {
        return new Shape(null, body);
    }

    private static Shape shape(DeviceType type) {
        return switch (type) {
            case ROUTER, SWITCH -> HARDWARE;
            case BACKBONE -> BACKBONE;
            case NIC -> NIC;
            case REGISTRY -> REGISTRY;
            case RACK -> RACK;
            case TAP -> TAP;
            default -> null;
        };
    }

    /** Null for a full block. */
    static VoxelShape outline(DeviceType type, Direction facing) {
        var shape = shape(type);
        return shape == null || shape.outline() == null ? null : shape.outline().get(facing);
    }

    /** Null for a full block. */
    static AABB body(DeviceType type, Direction facing) {
        var shape = shape(type);
        return shape == null ? null : Shapes4.turn(shape.body(), facing);
    }
}
