package dev.trunkline.mod.locker;

import dev.trunkline.mod.gui.Permissions;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * One slot of a locker as a chest of one row. The client sees an ordinary chest menu; here, on the server, a
 * visitor can only take, unless the slot keeps its code.
 */
public final class LockerMenu extends ChestMenu {
    private final LockerBlockEntity locker;
    private final int slot;
    private final boolean takeOnly;
    private final boolean reopens;
    /** How many of the things on the cursor came out of the row. */
    private int fromRow;

    LockerMenu(int id, Inventory inventory, LockerBlockEntity locker, int slot, boolean takeOnly, boolean reopens) {
        super(MenuType.GENERIC_9x1, id, inventory, new SimpleContainer(LockerContents.ROW), 1);
        this.locker = locker;
        this.slot = slot;
        this.takeOnly = takeOnly;
        this.reopens = reopens;
        var row = new Row(locker, slot);
        for (int i = 0; i < LockerContents.ROW; i++) {
            var shown = slots.get(i);
            var real = new Slot(row, i, shown.x, shown.y) {
                @Override
                public boolean mayPlace(ItemStack stack) {
                    return !takeOnly;
                }
            };
            real.index = i;
            slots.set(i, real);
        }
    }

    public LockerBlockEntity locker() {
        return locker;
    }

    /** The row of the locker this menu shows, counted from 0. */
    public int row() {
        return slot;
    }

    @Override
    public boolean stillValid(Player player) {
        var pos = locker.getBlockPos();
        return !locker.isRemoved() && player.level() == locker.getLevel()
                && locker.watches(slot, player.getUUID())
                // Opened from the owner's page: a password set or changed meanwhile ends it.
                && (!reopens || !(player instanceof ServerPlayer owner) || LockerScreens.manages(owner, locker))
                && player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)
                        <= Permissions.REACH * Permissions.REACH;
    }

    @Override
    public void clicked(int index, int button, ClickType type, Player player) {
        var held = getCarried().copy();
        var row = new ItemStack[LockerContents.ROW];
        for (int i = 0; i < row.length; i++) row[i] = slots.get(i).getItem().copy();
        super.clicked(index, button, type, player);
        var now = getCarried();
        boolean same = !held.isEmpty() && ItemStack.isSameItemSameComponents(held, now);
        if (!same) fromRow = 0;
        // What the row lost of the kind now held went to the cursor, if the cursor's amount changed with it.
        if (!same || now.getCount() != held.getCount()) {
            int taken = 0;
            for (int i = 0; i < row.length; i++) {
                if (ItemStack.isSameItemSameComponents(row[i], now)) taken += row[i].getCount();
                var there = slots.get(i).getItem();
                if (ItemStack.isSameItemSameComponents(there, now)) taken -= there.getCount();
            }
            fromRow += taken;
        }
        fromRow = Math.max(0, Math.min(fromRow, now.getCount()));
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        // Vanilla tops up a stack without asking the slot whether it takes anything.
        if (takeOnly && index >= LockerContents.ROW) return ItemStack.EMPTY;
        return super.quickMoveStack(player, index);
    }

    @Override
    public void removed(Player player) {
        var carried = getCarried();
        if (player instanceof ServerPlayer server && !carried.isEmpty()) {
            // What the inventory has no room for goes back into the row, not onto the floor. Only what came out
            // of the row: the player's own things stay with the player, and fall if they must, as anywhere.
            if (server.isAlive() && !server.hasDisconnected()) server.getInventory().add(carried);
            var back = carried.split(Math.min(fromRow, carried.getCount()));
            stow(back);
            carried.grow(back.getCount());
            fromRow = 0;
            setCarried(carried);
        }
        super.removed(player);
        if (player instanceof ServerPlayer server) {
            UUID id = player.getUUID();
            var fresh = locker.release(slot, id);
            if (reopens && !locker.isRemoved()) LockerScreens.closed(server, locker, slot, fresh);
        }
    }

    /** Puts as much of the stack into the row as fits, whoever the menu belongs to. */
    private void stow(ItemStack stack) {
        var row = locker.contents().rows;
        for (int i = 0; i < LockerContents.ROW && !stack.isEmpty(); i++) {
            var there = row.get(slot * LockerContents.ROW + i);
            if (ItemStack.isSameItemSameComponents(there, stack)) {
                int part = Math.min(stack.getCount(), there.getMaxStackSize() - there.getCount());
                if (part > 0) there.grow(stack.split(part).getCount());
            }
        }
        for (int i = 0; i < LockerContents.ROW && !stack.isEmpty(); i++) {
            if (row.get(slot * LockerContents.ROW + i).isEmpty()) {
                row.set(slot * LockerContents.ROW + i, stack.split(stack.getCount()));
            }
        }
        locker.stored();
    }

    /** A view of one row of the locker. */
    private record Row(LockerBlockEntity locker, int slot) implements Container {
        private int at(int index) {
            return slot * LockerContents.ROW + index;
        }

        @Override
        public int getContainerSize() {
            return LockerContents.ROW;
        }

        @Override
        public boolean isEmpty() {
            return locker.contents().empty(slot);
        }

        @Override
        public ItemStack getItem(int index) {
            return locker.contents().rows.get(at(index));
        }

        @Override
        public ItemStack removeItem(int index, int count) {
            var out = net.minecraft.world.ContainerHelper.removeItem(locker.contents().rows, at(index), count);
            if (!out.isEmpty()) setChanged();
            return out;
        }

        @Override
        public ItemStack removeItemNoUpdate(int index) {
            return net.minecraft.world.ContainerHelper.takeItem(locker.contents().rows, at(index));
        }

        @Override
        public void setItem(int index, ItemStack stack) {
            locker.contents().rows.set(at(index), stack);
            setChanged();
        }

        @Override
        public void setChanged() {
            locker.stored();
        }

        @Override
        public boolean stillValid(Player player) {
            return !locker.isRemoved();
        }

        @Override
        public void clearContent() {
            for (int i = 0; i < LockerContents.ROW; i++) setItem(i, ItemStack.EMPTY);
        }
    }
}
