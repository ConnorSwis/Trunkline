package dev.trunkline.gametest;

import dev.trunkline.mod.device.DevicePointer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;

/** Breaking a configured device and putting its item down again. */
final class Moves {
    private Moves() {
    }

    /** Breaks the device; nothing but its one item may fall. The item is taken out of the world. */
    static ItemStack take(GameTestHelper helper, BlockPos pos) {
        var item = helper.getBlockState(pos).getBlock().asItem();
        var at = helper.absolutePos(pos);
        helper.getLevel().destroyBlock(at, true);
        var drops = helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(at).inflate(2));
        helper.assertTrue(drops.size() == 1 && drops.get(0).getItem().is(item)
                && drops.get(0).getItem().getCount() == 1, "only the device drops: "
                + drops.stream().map(e -> e.getItem().toString()).toList());
        var stack = drops.get(0).getItem().copy();
        drops.get(0).discard();
        helper.assertTrue(stack.get(DevicePointer.TYPE) != null, "the item carries no device");
        return stack;
    }

    /** Places a copy of the stack, as a player placing it would. */
    static void put(GameTestHelper helper, BlockPos pos, ItemStack stack, ServerPlayer player) {
        var block = ((BlockItem) stack.getItem()).getBlock();
        helper.setBlock(pos, block);
        block.setPlacedBy(helper.getLevel(), helper.absolutePos(pos), helper.getBlockState(pos), player, stack.copy());
    }
}
