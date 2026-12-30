package dev.trunkline.mod.locker;

import dev.trunkline.core.locker.LockerBook;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.item.ItemStack;

/**
 * The stacks of a locker: six rows of nine.
 */
public final class LockerContents {
    public static final int ROW = 9;
    public static final int SIZE = LockerBook.SLOTS * ROW;

    public final NonNullList<ItemStack> rows = NonNullList.withSize(SIZE, ItemStack.EMPTY);

    public void clear() {
        rows.clear();
    }

    /**
     * Moves up to {@code count} things of one stack of {@code from} into a slot's row. What goes in is what
     * {@code from} really gave, which may be less than asked. Anything it gave which does not fit goes back, or to
     * {@code over} if it does not take it back. Returns how many went in.
     */
    public int pull(int slot, Container from, int fromSlot, int count, Consumer<ItemStack> over) {
        var wanted = from.getItem(fromSlot).copy();
        if (wanted.isEmpty()) return 0;
        int room = 0;
        for (int i = slot * ROW; i < (slot + 1) * ROW; i++) {
            var there = rows.get(i);
            if (there.isEmpty()) room += wanted.getMaxStackSize();
            else if (ItemStack.isSameItemSameComponents(there, wanted)) {
                room += Math.max(0, wanted.getMaxStackSize() - there.getCount());
            }
        }
        int ask = Math.min(Math.min(count, wanted.getCount()), room);
        if (ask <= 0) return 0;
        var got = from.removeItem(fromSlot, ask).copy();
        if (got.isEmpty()) return 0;
        int moved = 0;
        for (int i = slot * ROW; i < (slot + 1) * ROW && !got.isEmpty(); i++) {
            var there = rows.get(i);
            if (!there.isEmpty() && !ItemStack.isSameItemSameComponents(there, got)) continue;
            int part = Math.min(got.getMaxStackSize() - there.getCount(), got.getCount());
            if (part <= 0) continue;
            rows.set(i, got.copyWithCount(there.getCount() + part));
            got.shrink(part);
            moved += part;
        }
        if (!got.isEmpty()) {
            var there = from.getItem(fromSlot);
            if (there.isEmpty() && from.canPlaceItem(fromSlot, got)) from.setItem(fromSlot, got);
            else if (ItemStack.isSameItemSameComponents(there, got)
                    && there.getCount() + got.getCount() <= there.getMaxStackSize()) there.grow(got.getCount());
            else over.accept(got);
        }
        from.setChanged();
        return moved;
    }

    public void save(CompoundTag tag, HolderLookup.Provider registries) {
        var held = new CompoundTag();
        ContainerHelper.saveAllItems(held, rows, registries);
        tag.put("rows", held);
    }

    public void load(CompoundTag tag, HolderLookup.Provider registries) {
        clear();
        ContainerHelper.loadAllItems(tag.getCompound("rows"), rows, registries);
    }

    /** The slots as the device vault keeps them: the rows. */
    public List<ItemStack> list() {
        return new ArrayList<>(rows);
    }

    /** Puts back a vault's list. */
    public void set(List<ItemStack> stacks) {
        clear();
        for (int i = 0; i < SIZE && i < stacks.size(); i++) rows.set(i, stacks.get(i).copy());
    }

    public boolean empty(int slot) {
        for (int i = 0; i < ROW; i++) {
            if (!rows.get(slot * ROW + i).isEmpty()) return false;
        }
        return true;
    }

    public int count(int slot) {
        int out = 0;
        for (int i = 0; i < ROW; i++) out += rows.get(slot * ROW + i).getCount();
        return out;
    }
}
