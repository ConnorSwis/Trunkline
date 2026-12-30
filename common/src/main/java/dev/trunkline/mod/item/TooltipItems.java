package dev.trunkline.mod.item;

import dev.trunkline.mod.block.Lights;
import dev.trunkline.mod.block.PatchCableBlock;
import dev.trunkline.mod.device.DeviceHooks;
import dev.trunkline.mod.device.DevicePointer;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;

/** Items whose tooltip says in one line what they are for. */
public final class TooltipItems {
    private TooltipItems() {
    }

    /** The line {@code tooltip.trunkline.<id>}. */
    public static void describe(Item item, List<Component> lines) {
        lines.add(Component.translatable("tooltip.trunkline." + BuiltInRegistries.ITEM.getKey(item).getPath())
                .withStyle(ChatFormatting.GRAY));
    }

    /** What a device item which keeps settings says: name, short id, whether it holds things, how to clear it. */
    private static void describe(DevicePointer pointer, List<Component> lines) {
        lines.add(Component.translatable("tooltip.trunkline.device.kept").withStyle(ChatFormatting.AQUA));
        if (!pointer.label().isEmpty()) {
            lines.add(Component.translatable("tooltip.trunkline.device.name", pointer.label())
                    .withStyle(ChatFormatting.GRAY));
        }
        if (!pointer.tier().isEmpty()) {
            lines.add(Component.translatable("tooltip.trunkline.device.tier",
                    Component.translatable("gui.trunkline.tier." + pointer.tier())).withStyle(ChatFormatting.GOLD));
        }
        lines.add(Component.translatable("tooltip.trunkline.device.id", pointer.shortId())
                .withStyle(ChatFormatting.DARK_GRAY));
        if (pointer.contents()) {
            lines.add(Component.translatable("tooltip.trunkline.device.contents").withStyle(ChatFormatting.GOLD));
        }
        if (pointer.faxes() > 0) {
            lines.add(Component.translatable("tooltip.trunkline.device.faxes", pointer.faxes())
                    .withStyle(ChatFormatting.GOLD));
        }
        lines.add(Component.translatable(pointer.contents() ? "tooltip.trunkline.device.empty_first"
                : "tooltip.trunkline.device.clear").withStyle(ChatFormatting.GRAY));
    }

    public static final class OfBlock extends BlockItem {
        public OfBlock(Block block, Properties properties) {
            super(block, properties);
        }

        /** Patch cable clicked on patch cable goes on along the surface. */
        @Override
        public BlockPlaceContext updatePlacementContext(BlockPlaceContext context) {
            return getBlock() instanceof PatchCableBlock patch ? patch.placement(context) : context;
        }

        /** A device item which is destroyed lets the things inside fall out. */
        @Override
        public void onDestroyed(ItemEntity entity) {
            DeviceHooks.itemDestroyed(entity);
            super.onDestroyed(entity);
        }

        /** A device item carries the name its owner gave the device. */
        @Override
        public Component getName(ItemStack stack) {
            var pointer = stack.get(DevicePointer.TYPE);
            return pointer == null || pointer.label().isEmpty() ? super.getName(stack)
                    : Component.translatable("item.trunkline.device.named", super.getName(stack), pointer.label());
        }

        @Override
        public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
            describe(this, lines);
            var pointer = stack.get(DevicePointer.TYPE);
            if (pointer != null) describe(pointer, lines);
            if (getBlock().defaultBlockState().hasProperty(Lights.PROPERTY)) {
                lines.add(Component.translatable("tooltip.trunkline.lights").withStyle(ChatFormatting.DARK_GRAY));
            }
        }
    }

    public static final class Plain extends Item {
        public Plain(Properties properties) {
            super(properties);
        }

        @Override
        public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
            describe(this, lines);
        }
    }
}
