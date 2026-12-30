package dev.trunkline.mod.fax;

import dan200.computercraft.api.media.PrintoutContents;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.DeviceGrants;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.device.DeviceState;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.net.Positions;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The slots of a fax machine and how far each waiting fax has been printed. Paper, ink, the printed page and
 * the count of printed pages change together and are saved together (with the chunk), so that a crash can
 * neither lose supplies nor print a page twice. An idle machine does nothing but test one flag each tick: its
 * slots and its book wake it.
 */
public final class FaxBlockEntity extends DeviceBlockEntity implements WorldlyContainer {
    public static final int DOCUMENT = 0;
    public static final int PAPER = 1;
    public static final int INK = 2;
    public static final int OUTPUT = 3;
    public static final int OUTPUTS = 6;
    public static final int SIZE = OUTPUT + OUTPUTS;
    static final int PRINT_TICKS = 20;

    private static final int[] INPUT_SLOTS = { DOCUMENT, PAPER, INK };
    private static final int[] OUTPUT_SLOTS = { 3, 4, 5, 6, 7, 8 };

    private final NonNullList<ItemStack> items = NonNullList.withSize(SIZE, ItemStack.EMPTY);
    /** Pages printed of each stored fax, by {@link FaxBook.Received#key()}. */
    private final Map<String, Integer> printed = new LinkedHashMap<>();
    private final DeviceGrants grants = new DeviceGrants();
    private int working;
    private String printer = "ready";
    /** Something changed which may give the printer work. */
    private boolean dirty = true;
    private FaxLibrary watched;
    private String watchedKey;
    private final FaxLibrary.Watcher watcher = new FaxLibrary.Watcher() {
        @Override
        public void changed() {
            dirty = true;
        }

        @Override
        public void arrived(FaxBook.Received fax) {
            events(DeviceGrants.RECEIVE, "trunkline_fax_received", fax.seq(), fax.id());
        }

        @Override
        public void answered(FaxBook.Sent fax) {
            events(DeviceGrants.SEND, "trunkline_fax_sent", fax.id(), utf8(fax.state()),
                    fax.ref().isEmpty() ? null : utf8(fax.ref()));
        }
    };

    public FaxBlockEntity(BlockPos pos, BlockState state) {
        super(ModContent.FAX_ENTITY, pos, state);
    }

    /** "ready", "printing", "no_paper", "no_ink" or "output_full". */
    public String printer() {
        return printer;
    }

    /** Pages in the tray, and pages of faxes which are still to be printed. */
    public int pagesWaiting() {
        int pages = 0;
        for (int slot : OUTPUT_SLOTS) pages += items.get(slot).getCount();
        if (watched != null) {
            var book = watched.find(watchedKey);
            if (book != null) {
                for (var fax : book.received()) {
                    if (book.autoPrint() || fax.queued()) {
                        pages += fax.document().pages().size() - printedPages(fax);
                    }
                }
            }
        }
        return pages;
    }

    public boolean hasPaper() {
        return !items.get(PAPER).isEmpty();
    }

    /** A printed page lies in the tray, or a received one waits to be printed. */
    public boolean pageInTray() {
        for (int slot : OUTPUT_SLOTS) {
            if (!items.get(slot).isEmpty()) return true;
        }
        return !printer.equals("ready");
    }

    public int printedPages(FaxBook.Received fax) {
        return Math.min(printed.getOrDefault(fax.key(), 0), fax.document().pages().size());
    }

    /** The computers which may use this machine; only its owner or an operator changes them, on its screen. */
    public DeviceGrants grants() {
        return grants;
    }

    /** False if there is no room for another computer. */
    public boolean setGrant(int computer, int mask) {
        if (!grants.set(computer, mask & (DeviceGrants.SEND | DeviceGrants.RECEIVE | DeviceGrants.READ
                | DeviceGrants.ADMIN))) {
            return false;
        }
        setChanged();
        return true;
    }

    private boolean programReceives() {
        return grants.all().values().stream().anyMatch(mask -> (mask & DeviceGrants.RECEIVE) != 0);
    }

    /** Has a fax printed, or printed once more. The book it is in is given so that the request is kept. */
    void print(FaxLibrary library, String key, FaxBook book, FaxBook.Received fax) {
        if (printedPages(fax) >= fax.document().pages().size()) {
            printed.remove(fax.key());
            setChanged();
        }
        book.queue(fax.seq());
        library.changed(key);
    }

    private static ByteBuffer utf8(String text) {
        return ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
    }

    private void events(int rights, String event, Object... arguments) {
        if (peripheral() instanceof FaxEvents computers) computers.queue(rights, event, arguments);
    }

    private void printerState(String next) {
        if (next.equals(printer)) return;
        printer = next;
        events(DeviceGrants.RECEIVE | DeviceGrants.ADMIN, "trunkline_fax_supply", next);
    }

    private int freeOutput() {
        for (int slot : OUTPUT_SLOTS) {
            if (items.get(slot).isEmpty()) return slot;
        }
        return -1;
    }

    /** One page every {@link #PRINT_TICKS} ticks while there is something to print and to print it with. */
    void serverTick() {
        if (!dirty || level == null || level.getServer() == null) return;
        dirty = false;
        var library = FaxData.get(level.getServer()).library();
        if (watched != library) {
            watched = library;
            watchedKey = FaxLibrary.key(Positions.node(level, getBlockPos()));
        }
        library.watch(watchedKey, watcher);
        var book = library.find(watchedKey);
        if (book == null) {
            working = 0;
            printerState("ready");
            return;
        }
        if (book.programOwned() != programReceives()) {
            book.programOwned(programReceives());
            library.changed(watchedKey);
        }
        var faxes = book.received();
        if (printed.keySet().removeIf(key -> faxes.stream().noneMatch(f -> f.key().equals(key)))) {
            setChanged();
        }
        FaxBook.Received next = null;
        for (var fax : faxes) {
            if (printedPages(fax) == fax.document().pages().size()) {
                // Also repairs a book whose last write was lost after the chunk had kept the pages.
                if (book.markPrinted(fax.seq())) library.changed(watchedKey);
            } else if (next == null && (book.autoPrint() || fax.queued())) {
                next = fax;
            }
        }
        printerState(next == null ? "ready" : items.get(PAPER).isEmpty() ? "no_paper"
                : items.get(INK).isEmpty() ? "no_ink" : freeOutput() < 0 ? "output_full" : "printing");
        if (!printer.equals("printing")) {
            working = 0;
            return;
        }
        dirty = true;
        if (++working < PRINT_TICKS) return;
        working = 0;
        print(next);
        events(DeviceGrants.RECEIVE, "trunkline_fax_printed", next.seq(), printedPages(next),
                next.document().pages().size());
        if (printedPages(next) == next.document().pages().size() && book.markPrinted(next.seq())) {
            library.changed(watchedKey);
        }
    }

    private void print(FaxBook.Received fax) {
        int page = printedPages(fax);
        var stack = FaxPageItem.of(new FaxPage(fax.from(), fax.verified(), fax.at(), page + 1,
                fax.document().pages().size(), fax.document().title(), fax.document().pages().get(page)));
        int slot = freeOutput();
        items.get(PAPER).shrink(1);
        items.get(INK).shrink(1);
        items.set(slot, stack);
        printed.put(fax.key(), page + 1);
        setChanged();
    }

    @Override
    public void setChanged() {
        dirty = true;
        super.setChanged();
    }

    @Override
    public void setRemoved() {
        if (watched != null) watched.unwatch(watchedKey, watcher);
        watched = null;
        super.setRemoved();
    }

    @Override
    public void clearRemoved() {
        dirty = true;
        super.clearRemoved();
    }

    // ---- what stays with the machine when it is broken ----

    private FaxLibrary library() {
        return FaxData.get(level.getServer()).library();
    }

    private String bookKey() {
        return FaxLibrary.key(Positions.node(level, getBlockPos()));
    }

    /**
     * The fax side of this machine's vault record: stored faxes, contacts, blocked numbers, settings, rights,
     * printing progress and the things in the slots. Its number is the line's part.
     */
    public DeviceState vaultPart() {
        return new DeviceState() {
            @Override
            public String section() {
                return "fax";
            }

            @Override
            public CompoundTag exportState(HolderLookup.Provider registries) {
                var tag = new CompoundTag();
                var book = library().export(bookKey());
                if (book != null) tag.put("book", book);
                tag.put("grants", grants.save());
                var pages = new CompoundTag();
                printed.forEach(pages::putInt);
                tag.put("printed", pages);
                return tag;
            }

            @Override
            public void importState(CompoundTag state, DeviceState.Move move, HolderLookup.Provider registries) {
                grants.load(state.getCompound("grants"));
                printed.clear();
                var pages = state.getCompound("printed");
                for (var key : pages.getAllKeys()) printed.put(key, pages.getInt(key));
                if (state.contains("book") && !library().restore(FaxLibrary.key(move.to()), state.getCompound("book"))) {
                    TrunklineMod.LOG.error("Trunkline: the faxes of the machine moved to {} cannot be stored", move.to());
                }
                setChanged();
            }

            @Override
            public boolean isDefault() {
                return grants.all().isEmpty() && library().export(bookKey()) == null;
            }

            @Override
            public boolean mustBeWritten() {
                var book = library().find(bookKey());
                return book != null && (!book.received().isEmpty() || !book.sent().isEmpty());
            }

            @Override
            public void setAside() {
                library().setAside(bookKey());
            }

            @Override
            public void reset() {
                grants.clear();
                printed.clear();
                var library = library();
                var key = bookKey();
                if (library.find(key) != null) {
                    library.remove(key);
                    // An empty book at once: the machine goes on listening.
                    try {
                        library.book(key, FaxMachines.KEPT);
                    } catch (NetException e) {
                        TrunklineMod.LOG.warn("Trunkline: a reset fax machine has no book: {}", e.getMessage());
                    }
                }
                FaxScreens.forget(Positions.node(level, getBlockPos()));
                setChanged();
            }

            @Override
            public List<ItemStack> contents() {
                return items;
            }

            @Override
            public void clearContents() {
                items.clear();
                setChanged();
            }

            @Override
            public void setContents(List<ItemStack> contents) {
                for (int slot = 0; slot < Math.min(SIZE, contents.size()); slot++) {
                    items.set(slot, contents.get(slot).copy());
                }
                setChanged();
            }
        };
    }

    // ---- the slots ----

    /** A CC: Tweaked printout, a written book or a fax page. */
    public static boolean isDocument(ItemStack stack) {
        return stack.is(ModContent.FAX_PAGE) || stack.is(Items.WRITTEN_BOOK)
                && stack.has(DataComponents.WRITTEN_BOOK_CONTENT) || PrintoutContents.get(stack) != null;
    }

    @Override
    public boolean canPlaceItem(int slot, ItemStack stack) {
        return switch (slot) {
            case DOCUMENT -> isDocument(stack);
            case PAPER -> stack.is(Items.PAPER);
            case INK -> stack.getItem() instanceof DyeItem;
            default -> false;
        };
    }

    @Override
    public int[] getSlotsForFace(Direction side) {
        return side == Direction.DOWN ? OUTPUT_SLOTS : INPUT_SLOTS;
    }

    @Override
    public boolean canPlaceItemThroughFace(int slot, ItemStack stack, Direction side) {
        return canPlaceItem(slot, stack);
    }

    @Override
    public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction side) {
        return slot >= OUTPUT;
    }

    @Override
    public int getContainerSize() {
        return SIZE;
    }

    @Override
    public boolean isEmpty() {
        return items.stream().allMatch(ItemStack::isEmpty);
    }

    @Override
    public ItemStack getItem(int slot) {
        return items.get(slot);
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        var out = ContainerHelper.removeItem(items, slot, amount);
        if (!out.isEmpty()) setChanged();
        return out;
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        return ContainerHelper.takeItem(items, slot);
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        items.set(slot, stack);
        stack.limitSize(getMaxStackSize(stack));
        setChanged();
    }

    @Override
    public boolean stillValid(Player player) {
        // Asked every tick for an open screen: it must never load the machine's chunk.
        return level != null && player.level() == level && level.isLoaded(getBlockPos())
                && level.getBlockEntity(getBlockPos()) == this
                && player.position().distanceToSqr(getBlockPos().getCenter()) <= Permissions.REACH * Permissions.REACH;
    }

    @Override
    public void clearContent() {
        items.clear();
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ContainerHelper.saveAllItems(tag, items, registries);
        if (!printed.isEmpty()) {
            var pages = new CompoundTag();
            printed.forEach(pages::putInt);
            tag.put("printed", pages);
        }
        if (!grants.all().isEmpty()) tag.put("grants", grants.save());
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        items.clear();
        ContainerHelper.loadAllItems(tag, items, registries);
        printed.clear();
        var pages = tag.getCompound("printed");
        for (var key : pages.getAllKeys()) printed.put(key, pages.getInt(key));
        grants.clear();
        if (tag.contains("grants")) grants.load(tag.getCompound("grants"));
        dirty = true;
    }
}
