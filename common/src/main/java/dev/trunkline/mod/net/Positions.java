package dev.trunkline.mod.net;

import dev.trunkline.core.graph.NodePos;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

/** Conversion between Minecraft positions and graph positions. */
public final class Positions {
    private Positions() {
    }

    public static NodePos node(Level level, BlockPos pos) {
        return new NodePos(level.dimension().location().toString(), pos.getX(), pos.getY(), pos.getZ());
    }

    public static BlockPos block(NodePos pos) {
        return new BlockPos(pos.x(), pos.y(), pos.z());
    }

    public static ResourceKey<Level> dimension(NodePos pos) {
        return ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(pos.dim()));
    }
}
