package dev.trunkline.gametest;

import dev.trunkline.api.NetworkNodeBlock;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;

/**
 * What another mod would register: network blocks made only with the public API. Each loader registers
 * {@link #blocks()} in its own way; do not touch this class before the block registry is open.
 */
public final class ApiTestContent {
    static final class TestBlock extends NetworkNodeBlock {
        TestBlock(Role role) {
            super(role, BlockBehaviour.Properties.of().strength(1));
        }
    }

    static final Block SERVICE = new TestBlock(NetworkNodeBlock.Role.SERVICE);
    static final Block HUB = new TestBlock(NetworkNodeBlock.Role.SWITCH);

    public static Map<ResourceLocation, Block> blocks() {
        var blocks = new LinkedHashMap<ResourceLocation, Block>();
        blocks.put(ResourceLocation.fromNamespaceAndPath("trunkline_test", "service"), SERVICE);
        blocks.put(ResourceLocation.fromNamespaceAndPath("trunkline_test", "hub"), HUB);
        return blocks;
    }
}
