package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlock;
import dev.trunkline.mod.block.DeviceBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class BlockGameTests {
    /**
     * A device's codes, passwords and settings are kept by its position, so anything which moves blocks about (a
     * moving contraption) has to leave devices where they are. Cables keep nothing and may be moved.
     */
    @GameTest(template = EMPTY_STRUCTURE)
    public void devicesAreTaggedAsNotToBeRelocated(GameTestHelper helper) {
        var tag = TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath("c",
                "relocation_not_supported"));
        int devices = 0;
        for (var block : BuiltInRegistries.BLOCK) {
            if (!BuiltInRegistries.BLOCK.getKey(block).getNamespace().equals("trunkline")
                    || !(block instanceof DeviceBlock)) {
                continue;
            }
            devices++;
            helper.assertTrue(block.defaultBlockState().is(tag), "may be relocated: " + block);
        }
        helper.assertTrue(devices >= 11, "only " + devices + " device blocks found");
        helper.assertTrue(!ModContent.COPPER_CABLE.defaultBlockState().is(tag), "a cable is held in place");
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void placingAndBreakingBlocksUpdatesTheGraph(GameTestHelper helper) {
        Block[] blocks = { ModContent.COPPER_CABLE, ModContent.FIBER_CABLE, ModContent.NETWORK_INTERFACE,
                ModContent.NETWORK_SWITCH, ModContent.ROUTER, ModContent.REGISTRY_NODE };
        NodeKind[] kinds = { NodeKind.CABLE, NodeKind.CABLE, NodeKind.NIC, NodeKind.SWITCH, NodeKind.ROUTER,
                NodeKind.REGISTRY };
        for (int i = 0; i < blocks.length; i++) {
            var pos = new BlockPos(i, 2, 1);
            helper.setBlock(pos, blocks[i]);
            var node = Network.node(helper, pos);
            helper.assertTrue(node != null && node.kind() == kinds[i], "wrong node for " + blocks[i] + ": " + node);
            boolean device = kinds[i] != NodeKind.CABLE;
            helper.assertTrue(device == (Network.engine(helper).deviceId(Network.pos(helper, pos)) != null),
                    "device id of " + blocks[i]);
        }
        helper.assertTrue(Network.node(helper, new BlockPos(0, 2, 1)).medium() == Medium.COPPER, "copper medium");
        helper.assertTrue(Network.node(helper, new BlockPos(1, 2, 1)).medium() == Medium.FIBER, "fibre medium");
        // The fibre cable is drawn joined to the interface, but not to the copper cable.
        var fibre = helper.getBlockState(new BlockPos(1, 2, 1));
        helper.assertTrue(fibre.getValue(PipeBlock.EAST) && !fibre.getValue(PipeBlock.WEST), "cable shape: " + fibre);

        for (int i = 0; i < blocks.length; i++) {
            var pos = new BlockPos(i, 2, 1);
            helper.destroyBlock(pos);
            helper.assertTrue(Network.node(helper, pos) == null, "node left behind by " + blocks[i]);
        }
        helper.assertTrue(!helper.getBlockState(new BlockPos(1, 2, 1)).is(ModContent.FIBER_CABLE), "not broken");
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void playerPlacementRecordsTheOwnerAndBlocksDropThemselves(GameTestHelper helper) {
        var floor = new BlockPos(1, 1, 1);
        var placed = floor.above();
        helper.setBlock(floor, Blocks.STONE);
        var player = helper.makeMockServerPlayerInLevel();
        try {
            var stack = new ItemStack(ModContent.ROUTER);
            player.setItemInHand(InteractionHand.MAIN_HAND, stack);
            var target = helper.absolutePos(floor);
            var hit = new BlockHitResult(Vec3.atCenterOf(target), Direction.UP, target, false);
            stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));

            helper.assertTrue(helper.getBlockState(placed).is(ModContent.ROUTER), "the item did not place a router");
            var entity = (DeviceBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(placed));
            helper.assertTrue(player.getUUID().equals(entity.owner()), "block entity owner");
            var owner = Network.node(helper, placed).attribute("owner");
            helper.assertTrue(owner.equals(player.getUUID().toString()), "graph owner was '" + owner + "'");
        } finally {
            helper.getLevel().getServer().getPlayerList().remove(player);
        }

        helper.getLevel().destroyBlock(helper.absolutePos(placed), true);
        var drops = helper.getLevel().getEntitiesOfClass(ItemEntity.class,
                new AABB(helper.absolutePos(placed)).inflate(2));
        helper.assertTrue(drops.stream().anyMatch(e -> e.getItem().is(ModContent.ROUTER.asItem())), "no router dropped");
        drops.forEach(ItemEntity::discard);
        helper.assertTrue(Network.node(helper, placed) == null, "node left behind");
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void everyBlockHasARecipeAndALootTable(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        for (var block : ModContent.blocks()) {
            var id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block);
            var recipe = server.getRecipeManager().byKey(id);
            helper.assertTrue(recipe.isPresent()
                    && recipe.get().value().getResultItem(helper.getLevel().registryAccess()).is(block.asItem()),
                    "recipe of " + id);
            var drops = Block.getDrops(block.defaultBlockState(), helper.getLevel(), helper.absolutePos(BlockPos.ZERO), null);
            helper.assertTrue(drops.size() == 1 && drops.getFirst().is(block.asItem()), "drops of " + id + ": " + drops);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void chunkReconciliationRepairsTheGraph(GameTestHelper helper) {
        var real = new BlockPos(1, 2, 1);
        var ghost = new BlockPos(3, 2, 1);
        helper.setBlock(real, ModContent.NETWORK_SWITCH);
        var engine = Network.engine(helper);
        // As after a crash or a world editor: one block is missing from the graph, one node has no block.
        engine.remove(Network.pos(helper, real));
        engine.put(NodeSpec.device(Network.pos(helper, ghost), NodeKind.NIC));

        var service = Network.service(helper);
        service.reconcile(helper.getLevel(), new ChunkPos(helper.absolutePos(real)));
        service.reconcile(helper.getLevel(), new ChunkPos(helper.absolutePos(ghost)));

        var node = Network.node(helper, real);
        helper.assertTrue(node != null && node.kind() == NodeKind.SWITCH, "block not added: " + node);
        helper.assertTrue(Network.node(helper, ghost) == null, "stale node not removed");
        DeviceId id = engine.deviceId(Network.pos(helper, real));
        service.reconcile(helper.getLevel(), new ChunkPos(helper.absolutePos(real)));
        helper.assertTrue(id.equals(engine.deviceId(Network.pos(helper, real))), "reconciling again changed the device");
        Network.clear(helper, real);
        helper.succeed();
    }
}
