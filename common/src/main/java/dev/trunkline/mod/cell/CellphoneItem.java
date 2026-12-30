package dev.trunkline.mod.cell;

import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.SlotAccess;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickAction;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

/** The cellphone. All it carries itself is a random id; everything else is world data kept under that id. */
public final class CellphoneItem extends Item {
    public static final DataComponentType<UUID> PHONE_ID = DataComponentType.<UUID>builder()
            .persistent(UUIDUtil.CODEC).networkSynchronized(UUIDUtil.STREAM_CODEC).build();

    public CellphoneItem(Properties properties) {
        super(properties);
    }

    /** The id of the phone in this stack, or null if it has none yet or is not a cellphone. */
    public static UUID id(ItemStack stack) {
        return stack.getItem() instanceof CellphoneItem ? stack.get(PHONE_ID) : null;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        var stack = player.getItemInHand(hand);
        var other = player.getItemInHand(hand == InteractionHand.MAIN_HAND ? InteractionHand.OFF_HAND
                : InteractionHand.MAIN_HAND);
        if (other.getItem() instanceof SimCardItem
                && (stack.get(SimCardItem.SIM) == null || other.get(SimCardItem.LABEL) != null)) {
            if (player instanceof ServerPlayer server) putInAndOpen(server, stack, other);
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
        }
        if (player instanceof ServerPlayer server) {
            var service = CellService.current();
            if (service != null) service.open(server, stack);
            else server.displayClientMessage(Component.translatable("gui.trunkline.cell.error.unavailable"), true);
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }

    static void putInAndOpen(ServerPlayer player, ItemStack phone, ItemStack card) {
        if (!SimCardItem.putIn(player, phone, card)) return;
        var service = CellService.current();
        if (service != null) service.open(player, phone);
    }

    /** Right-clicked in the inventory with a SIM on the cursor, as a bundle is. */
    @Override
    public boolean overrideOtherStackedOnMe(ItemStack stack, ItemStack other, Slot slot, ClickAction action,
            Player player, SlotAccess access) {
        if (action != ClickAction.SECONDARY || !(other.getItem() instanceof SimCardItem)
                || !slot.allowModification(player)) return false;
        SimCardItem.putIn(player, stack, other);
        return true;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
        lines.add(Component.translatable("tooltip.trunkline.cellphone").withStyle(ChatFormatting.GRAY));
    }
}
