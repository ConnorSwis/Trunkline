package dev.trunkline.mod.fax;

import dev.trunkline.platform.Platform;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/** The slots of a fax machine and the player's inventory. */
public final class FaxMenu extends AbstractContainerMenu {
    /** Where the slots are, within the left panel of the screen. */
    public static final int DOCUMENT_X = 8;
    public static final int PAPER_X = 68;
    public static final int INK_X = 128;
    public static final int INPUT_Y = 36;
    public static final int OUTPUT_X = 32;
    public static final int OUTPUT_Y = 68;
    public static final int INVENTORY_X = 8;
    public static final int INVENTORY_Y = 118;
    public static final int HOTBAR_Y = 176;

    public static final MenuType<FaxMenu> TYPE = Platform.get().blockMenu(
            (id, inventory, pos) -> new FaxMenu(id, inventory, new SimpleContainer(FaxBlockEntity.SIZE), pos));

    private final Container machine;
    private final BlockPos pos;

    FaxMenu(int id, Inventory inventory, Container machine, BlockPos pos) {
        super(TYPE, id);
        this.machine = machine;
        this.pos = pos;
        addSlot(input(FaxBlockEntity.DOCUMENT, DOCUMENT_X));
        addSlot(input(FaxBlockEntity.PAPER, PAPER_X));
        addSlot(input(FaxBlockEntity.INK, INK_X));
        for (int i = 0; i < FaxBlockEntity.OUTPUTS; i++) {
            addSlot(new Slot(machine, FaxBlockEntity.OUTPUT + i, OUTPUT_X + i * 18, OUTPUT_Y) {
                @Override
                public boolean mayPlace(ItemStack stack) {
                    return false;
                }
            });
        }
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                addSlot(new Slot(inventory, 9 + row * 9 + col, INVENTORY_X + col * 18, INVENTORY_Y + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) addSlot(new Slot(inventory, col, INVENTORY_X + col * 18, HOTBAR_Y));
    }

    private Slot input(int slot, int x) {
        return new Slot(machine, slot, x, INPUT_Y) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                // The client's copy cannot tell; the server decides.
                return !(machine instanceof FaxBlockEntity entity) || entity.canPlaceItem(slot, stack);
            }
        };
    }

    public BlockPos pos() {
        return pos;
    }

    @Override
    public boolean stillValid(Player player) {
        return machine.stillValid(player);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        var slot = slots.get(index);
        if (!slot.hasItem()) return ItemStack.EMPTY;
        var stack = slot.getItem();
        var before = stack.copy();
        boolean moved = index < FaxBlockEntity.SIZE
                ? moveItemStackTo(stack, FaxBlockEntity.SIZE, slots.size(), true)
                : moveItemStackTo(stack, 0, FaxBlockEntity.OUTPUT, false);
        if (!moved) return ItemStack.EMPTY;
        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
        else slot.setChanged();
        return before;
    }
}
