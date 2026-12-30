package dev.trunkline.mod.locker;

import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.locker.LockerBook;
import dev.trunkline.core.locker.LockerException;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.device.DeviceState;
import dev.trunkline.mod.net.Positions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A locker's six slots. It is not a container to the world, so hoppers neither fill nor empty it. Its codes are in
 * {@link LockerData}; slots are counted from 0. Server thread only, but for the constructor and saving.
 */
public final class LockerBlockEntity extends DeviceBlockEntity {
    private static final SecureRandom RANDOM = new SecureRandom();

    private final LockerContents contents = new LockerContents();
    /** Who has each slot open, and how many things it held then. */
    private final Map<Integer, UUID> viewers = new HashMap<>();
    private final Map<Integer, Integer> before = new HashMap<>();
    private boolean synced;
    private boolean ending;

    public LockerBlockEntity(BlockPos pos, BlockState state) {
        super(ModContent.LOCKER_ENTITY, pos, state);
    }

    public boolean canManage(Player player) {
        return player.hasPermissions(2) || player.getUUID().equals(owner());
    }

    private NodePos node() {
        return Positions.node(level, getBlockPos());
    }

    private LockerData data() {
        return LockerData.get(((ServerLevel) level).getServer());
    }

    /** The locker's record, which agrees with the block from the first time it is asked for. */
    public LockerData.Entry entry() {
        var entry = data().entry(node());
        var owner = owner();
        // A locker which vanished unnoticed left its record: the next one here, of somebody else, starts blank.
        if (entry.owner != null && owner != null && !entry.owner.equals(owner)) {
            var service = dev.trunkline.mod.net.NetworkService.current();
            if (service != null) service.lockers().leave(node());
            entry.book.reset();
            entry.key = "";
            entry.attached = false;
            entry.setPassword(null);
            if (service != null && service.engine() != null && service.engine().node(node()) != null) {
                service.engine().setDevicePassword(node(), null);
            }
            entry.owner = null;
            synced = false;
        }
        if (!synced) {
            synced = true;
            adopt(entry);
            mirror(entry);
        }
        return entry;
    }

    /** Things in a slot without a code (a lost file, a copied block) get a fresh one. */
    private void adopt(LockerData.Entry entry) {
        var occupied = new boolean[LockerBook.SLOTS];
        for (int slot = 0; slot < occupied.length; slot++) occupied[slot] = !contents.empty(slot);
        entry.book.adopt(occupied, RANDOM);
    }

    private void mirror(LockerData.Entry entry) {
        if (owner() != null) entry.owner = owner();
        for (int slot = 0; slot < LockerBook.SLOTS; slot++) entry.setItems(slot, summary(slot));
        entry.changed();
    }

    /** What is in a slot, as {@code {name, count}}, one row for each kind of thing. */
    public List<Map<String, Object>> summary(int slot) {
        var counts = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < LockerContents.ROW; i++) {
            var stack = contents.rows.get(slot * LockerContents.ROW + i);
            if (!stack.isEmpty()) {
                counts.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
            }
        }
        var out = new ArrayList<Map<String, Object>>();
        counts.forEach((name, count) -> out.add(Map.of("name", name, "count", count)));
        return out;
    }

    public LockerContents contents() {
        return contents;
    }

    /** The stacks were changed. */
    public void stored() {
        setChanged();
        if (level instanceof ServerLevel && !ending) mirror(entry());
    }

    @Override
    public void setOwner(UUID owner) {
        boolean another = !java.util.Objects.equals(owner(), owner);
        super.setOwner(owner);
        // The client is told who may mine it.
        if (another) tellClients();
        synced = false;
    }

    private void events(int slot, String what) {
        if (entry().attached && peripheral() instanceof LockerPeripheral computers) computers.queue(slot, what);
    }

    // ---- codes ----

    /** Takes a slot into use, or gives it another code; a random one if {@code code} is null. */
    public String setCode(int slot, String code) {
        var entry = entry();
        var out = entry.book.setCode(slot, code, RANDOM);
        entry.changed();
        return out;
    }

    public void clearCode(int slot) {
        // A slot looks empty while its holder has everything on the cursor.
        if (busy(slot)) throw new LockerException("busy", "somebody has that slot open");
        var entry = entry();
        entry.book.clear(slot, contents.empty(slot));
        entry.changed();
    }

    public void keepCode(int slot, boolean keep) {
        var entry = entry();
        entry.book.keep(slot, keep);
        entry.changed();
    }

    // ---- open slots ----

    public boolean busy(int slot) {
        return viewers.containsKey(slot);
    }

    boolean watches(int slot, UUID player) {
        return player.equals(viewers.get(slot));
    }

    /** One player at a time has a slot open. False if somebody else does. */
    boolean take(int slot, UUID player) {
        if (viewers.containsKey(slot)) return false;
        viewers.put(slot, player);
        before.put(slot, contents.count(slot));
        entry().open.add(slot);
        events(slot, "opened");
        return true;
    }

    /**
     * A slot was closed. Returns the fresh code if things were put into a free slot, else null.
     */
    String release(int slot, UUID player) {
        if (!player.equals(viewers.remove(slot))) return null;
        int had = before.remove(slot);
        var record = data().find(node());
        if (record != null) record.open.remove(slot);
        int has = contents.count(slot);
        if (ending) return null;
        var entry = entry();
        String fresh = null;
        if (has > 0 && !entry.book.used(slot)) fresh = entry.book.setCode(slot, null, RANDOM);
        else entry.book.closed(slot, had > 0, has > 0);
        entry.changed();
        stored();
        if (has > had) events(slot, "filled");
        else if (has == 0 && had > 0) events(slot, "emptied");
        return fresh;
    }

    /** The block is going: open slots close first, so that what is carried is back where it belongs. */
    void closeViewers() {
        ending = true;
        if (!(level instanceof ServerLevel server)) return;
        for (var id : List.copyOf(viewers.values())) {
            var player = server.getServer().getPlayerList().getPlayer(id);
            if (player != null && player.containerMenu instanceof LockerMenu) player.closeContainer();
        }
        for (var player : server.players()) {
            if (player.containerMenu instanceof LockerMenu menu && menu.locker() == this) player.closeContainer();
        }
    }

    /** For a player, or a test, who holds the menu without being in the player list. */
    void forgetViewers() {
        var record = level instanceof ServerLevel ? data().find(node()) : null;
        if (record != null) record.open.clear();
        viewers.clear();
        before.clear();
    }

    // ---- loading for shops ----

    /**
     * Moves up to {@code count} things of one stack of {@code from} into the slot, which gets a random code if it
     * was free. Returns how many went in.
     */
    int load(int slot, Container from, int fromSlot, int count) {
        if (slot < 0 || slot >= LockerBook.SLOTS) {
            throw new LockerException("invalid", "a locker has slots 1 to " + LockerBook.SLOTS);
        }
        if (fromSlot < 0 || fromSlot >= from.getContainerSize() || count < 1) {
            throw new LockerException("invalid", "no such stack");
        }
        if (from instanceof net.minecraft.world.WorldlyContainer sided
                && !sided.canTakeItemThroughFace(fromSlot, from.getItem(fromSlot), net.minecraft.core.Direction.DOWN)) {
            throw new LockerException("denied", "that slot gives nothing out");
        }
        if (busy(slot)) throw new LockerException("busy", "somebody has that slot open");
        int moved = contents.pull(slot, from, fromSlot, count, over -> Containers.dropItemStack(level,
                getBlockPos().getX(), getBlockPos().getY() + 1, getBlockPos().getZ(), over));
        if (moved > 0) {
            var entry = entry();
            if (!entry.book.used(slot)) entry.book.setCode(slot, null, RANDOM);
            stored();
            events(slot, "filled");
        }
        return moved;
    }

    // ---- taking out by program ----

    /** Who has a slot open while a program empties it: no player has this id. */
    private static final UUID PROGRAM = new UUID(0, 0);

    /**
     * Moves up to {@code count} things of a slot into an inventory beside the locker, as many as fit, as if the
     * slot were opened, emptied into it and closed. Returns how many went. What does not fit stays.
     */
    int unload(int slot, Container to, Direction face, int count) {
        if (count < 1) throw new LockerException("invalid", "a count is 1 or more");
        if (!take(slot, PROGRAM)) throw new LockerException("busy", "somebody has that slot open");
        int moved = 0;
        try {
            for (int i = slot * LockerContents.ROW; i < (slot + 1) * LockerContents.ROW && moved < count; i++) {
                var stack = contents.rows.get(i);
                if (stack.isEmpty()) continue;
                int went = insert(to, stack.copyWithCount(Math.min(stack.getCount(), count - moved)), face);
                if (went > 0) {
                    stack.shrink(went);
                    if (stack.isEmpty()) contents.rows.set(i, ItemStack.EMPTY);
                    moved += went;
                }
            }
        } finally {
            release(slot, PROGRAM);
        }
        return moved;
    }

    /** As a hopper puts in; returns how many of the stack went. */
    private static int insert(Container to, ItemStack stack, Direction face) {
        int had = stack.getCount();
        int left = HopperBlockEntity.addItem(null, to, stack, face).getCount();
        to.setChanged();
        return had - left;
    }

    // ---- what stays with a locker which is moved (internet contract section 14) ----

    public DeviceState vaultPart() {
        return new DeviceState() {

            @Override
            public String section() {
                return "locker";
            }

            @Override
            public CompoundTag exportState(HolderLookup.Provider registries) {
                return LockerData.saveSettings(entry());
            }

            @Override
            public void importState(CompoundTag state, DeviceState.Move move, HolderLookup.Provider registries) {
                var service = dev.trunkline.mod.net.NetworkService.current();
                if (service != null) service.lockers().blockRemoved(node());
                var entry = data().entry(node());
                entry.owner = owner();
                LockerData.loadSettings(entry, state);
                entry.changed();
                synced = false;
                if (service != null) service.lockers().blockPresent(node());
                setChanged();
            }

            @Override
            public boolean isDefault() {
                var entry = entry();
                return !entry.book.anyUsed() && entry.key.isEmpty() && !entry.attached && entry.wifiDevice == 0
                        && entry.passwordStamp() == null;
            }

            @Override
            public void reset() {
                var service = dev.trunkline.mod.net.NetworkService.current();
                var entry = entry();
                entry.book.reset();
                entry.key = "";
                entry.attached = false;
                if (service != null) {
                    service.lockers().setPassword(LockerBlockEntity.this, null);
                    service.lockers().leave(node());
                } else {
                    entry.setPassword(null);
                }
                adopt(entry);
                entry.changed();
                setChanged();
            }

            @Override
            public List<ItemStack> contents() {
                var list = contents.list();
                return list.stream().allMatch(ItemStack::isEmpty) ? List.of() : list;
            }

            @Override
            public void clearContents() {
                contents.clear();
                setChanged();
            }

            @Override
            public void setContents(List<ItemStack> stacks) {
                contents.set(stacks);
                setChanged();
                synced = false;
                entry();
            }
        };
    }

    // ---- saving ----

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        contents.save(tag, registries);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        contents.load(tag, registries);
        synced = false;
    }

    /** The client learns the owner, to know whether it may mine the block, and the accent colour. */
    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        var tag = super.getUpdateTag(registries);
        if (owner() != null) tag.putUUID("owner", owner());
        return tag;
    }

    /** Whether this player is a real one at the block: machines which click are not. */
    static boolean realPlayer(ServerPlayer player) {
        return player.server.getPlayerList().getPlayer(player.getUUID()) == player;
    }
}
