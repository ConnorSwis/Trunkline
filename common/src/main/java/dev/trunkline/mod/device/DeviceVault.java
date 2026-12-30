package dev.trunkline.mod.device;

import dev.trunkline.core.device.VaultBook;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.TrunklineConfig;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.mod.persist.Handle;
import dev.trunkline.mod.persist.WorldStore;
import dev.trunkline.platform.Platform;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Where the state of a broken device waits ({@code data/trunkline/devices.dat}), and the one place which parks,
 * claims and clears it (internet contract section 14). The rules are {@link VaultBook}'s. Server thread.
 *
 * <p>A change is written soon, except where things are moved: a park with things in it, and taking them out again,
 * are on disk first. If the file cannot be used, the vault is off: nothing is parked, claimed or overwritten.
 */
public final class DeviceVault {
    static final String FILE = "devices";

    private final MinecraftServer server;
    private final VaultBook<DeviceRecord> book;
    private final Handle handle;
    private final boolean broken;
    /** When a device was parked, and which were claimed since the world was last saved. Not stored. */
    private final Map<UUID, Integer> parkedTick = new HashMap<>();
    private final Set<UUID> claimed = new HashSet<>();

    public static DeviceVault get(MinecraftServer server) {
        var store = WorldStore.get(server);
        return store.attachment(FILE, () -> new DeviceVault(server, store));
    }

    private DeviceVault(MinecraftServer server, WorldStore store) {
        this.server = server;
        this.book = new VaultBook<>(limits());
        this.handle = store.register(FILE, this::snapshot);
        boolean failed = false;
        try {
            var tag = handle.load();
            if (tag != null) read(tag);
        } catch (RuntimeException e) {
            TrunklineMod.LOG.error("Trunkline cannot use data/trunkline/{}.dat; broken devices keep nothing until it "
                    + "can be read", FILE, e);
            failed = true;
        }
        this.broken = failed;
        book.expire(System.currentTimeMillis());
        settle();
    }

    private static boolean networkRunning() {
        var service = NetworkService.current();
        return service != null && service.engine() != null;
    }

    private static VaultBook.Limits limits() {
        var service = NetworkService.current();
        var devices = service == null ? new TrunklineConfig.Devices() : service.config().devices;
        return new VaultBook.Limits(devices.maxParked, devices.maxParkedPerOwner,
                devices.keepClearedDays * 24L * 3600 * 1000);
    }

    // ---- parking and claiming ----

    /**
     * The world was saved: what a placed device was claimed with is in its chunk from here on, so the record
     * forgets it. A block which later vanishes unnoticed then brings back no goods which were since taken.
     */
    public void worldSaved() {
        for (var each = claimed.iterator(); each.hasNext();) {
            var entry = broken ? null : book.get(each.next());
            if (entry != null && entry.live() && entry.data() != null && stillThere(entry)) {
                // The record stays until the chunk is written: not after /save-off, and a save without flush
                // leaves out a chunk which it wrote in the last seconds.
                var node = NodePos.parse(entry.pos());
                var level = server.getLevel(Positions.dimension(node));
                if (level != null) {
                    var at = Positions.block(node);
                    var chunk = level.getChunkSource().getChunkNow(at.getX() >> 4, at.getZ() >> 4);
                    if (level.noSave || chunk != null && chunk.isUnsaved()) continue;
                }
                if (book.strip(entry.id(), entry.data().withoutStored())) handle.markDirty();
            }
            each.remove();
        }
    }

    /**
     * The block at {@code pos} is going; its block entity is still there. True if its state was parked: the things
     * in it are then held here and its slots are empty. False if there was nothing to keep, or it cannot be kept;
     * the block then falls as a plain item and its things fall out. Calling it again for the same removal does
     * nothing and answers the same.
     */
    public boolean park(ServerLevel level, BlockPos pos) {
        var entity = level.getBlockEntity(pos);
        if (!(entity instanceof DeviceHolder holder)) return false;
        if (broken) {
            DeviceParts.of(level, pos, entity).forEach(DeviceState::setAside);
            return false;
        }
        if (holder.deviceParked()) {
            var entry = holder.deviceId() == null ? null : book.get(holder.deviceId());
            return entry != null && !entry.live();
        }
        var parts = DeviceParts.of(level, pos, entity);
        if (parts.isEmpty()) return false;
        if (Platform.get().undoingPlacement(level) && unclaim(level, pos, holder, parts)) return true;
        if (holder.deviceId() != null) identify(level, pos, holder, entity, parts);
        holder.setDeviceParked(true);
        var at = Positions.node(level, pos).toString();
        boolean kept = keeps(holder.owner());
        if (!configured(parts) || !kept) {
            if (!kept) parts.forEach(DeviceState::setAside);
            if (holder.deviceId() != null) {
                book.forget(holder.deviceId());
                handle.markDirty();
            }
            return false;
        }
        var id = identify(level, pos, holder, entity, parts);
        var record = gather(level, parts);
        int gen = book.pointerGen(id);
        var kind = kind(entity);
        boolean parked = book.park(id, at, kind, holder.owner(), label(parts), record.hasItems(), record,
                System.currentTimeMillis());
        settle();
        if (!parked) {
            // The things fall out; no item handed out for this removal may claim the id.
            parts.forEach(DeviceState::setAside);
            book.forget(id);
            handle.markDirty();
            TrunklineMod.LOG.warn("Trunkline: the device at {} could not be kept (vault full); it drops as a plain "
                    + "item and its settings are lost", at);
            return false;
        }
        parkedTick.put(id, server.getTickCount());
        if ((record.hasItems() || parts.stream().anyMatch(DeviceState::mustBeWritten)) && !handle.writeNow()) {
            // Not on disk: the things fall out, so the record must not hold them too. The settings stay with it.
            book.strip(id, record.withoutStored());
            parts.forEach(DeviceState::setAside);
            handle.markDirty();
            TrunklineMod.LOG.warn("Trunkline: the vault cannot be written, so the things of the device at {} fall "
                    + "out; its settings are kept and written later", at);
            return false;
        }
        parts.forEach(DeviceState::clearContents);
        handle.markDirty();
        return true;
    }

    /**
     * The removal undoes the placement which claimed this record: it goes back as it was, the item's generation
     * included, and the slots are emptied so that nothing falls out. False if the placement claimed nothing.
     */
    private boolean unclaim(ServerLevel level, BlockPos pos, DeviceHolder holder, List<DeviceState> parts) {
        var entry = holder.deviceId() == null ? null : book.get(holder.deviceId());
        if (entry == null || entry.data() == null) return false;
        boolean contents = entry.data().hasItems();
        if (!book.unclaim(entry.id(), Positions.node(level, pos).toString(), label(parts), contents,
                System.currentTimeMillis())) {
            return false;
        }
        holder.setDeviceParked(true);
        parts.forEach(DeviceState::clearContents);
        handle.markDirty();
        // If this fails the file still has the record live where no block stands, which can be claimed as well.
        if (contents) handle.writeNow();
        return true;
    }

    /** What the record behind an unused item keeps of one of its parts, or null. */
    public net.minecraft.nbt.CompoundTag parked(DevicePointer pointer, String section) {
        var entry = broken ? null : book.get(pointer.id());
        return entry == null || entry.live() || entry.data() == null ? null : entry.data().section(section);
    }

    /**
     * An item pointing at a record was placed: applies the record to the block entity at {@code pos}. False leaves
     * a blank device (stale or copied item, another kind of block, cleared, unknown).
     */
    public boolean claim(ServerLevel level, BlockPos pos, DevicePointer pointer) {
        var entity = level.getBlockEntity(pos);
        if (broken || !(entity instanceof DeviceHolder holder)) return false;
        // Without the network there is nowhere to put a network device's settings. Claiming would mark the record
        // live and lose them at the next break; it stays parked for an operator instead.
        if (entity instanceof DeviceBlockEntity device && device.type().kind() != null && !networkRunning()) {
            TrunklineMod.LOG.warn("Trunkline: the network is off, so the device {} placed at {} is blank; its "
                    + "settings stay kept", pointer.shortId(), Positions.node(level, pos));
            return false;
        }
        var to = Positions.node(level, pos);
        var entry = book.claim(pointer.id(), pointer.gen(), to.toString(), kind(entity), this::stillThere);
        if (entry == null) return false;
        // Taking things out of the vault is on disk first, or a crash leaves them both here and there.
        if (entry.data().mustBeWritten() && !handle.writeNow()) {
            book.restore(entry);
            handle.markDirty();
            TrunklineMod.LOG.warn("Trunkline: the vault cannot be written, so the device {} placed at {} is blank; "
                    + "what it held stays kept for an operator", pointer.shortId(), to);
            return false;
        }
        holder.setDeviceId(entry.id());
        holder.setOwner(entry.owner());
        claimed.add(entry.id());
        putBack(level, pos, entity, entry, true);
        return true;
    }

    private void putBack(ServerLevel level, BlockPos pos, BlockEntity entity, VaultBook.Entry<DeviceRecord> entry,
            boolean things) {
        DeviceHooks.registerNode(level, pos, entry.owner());
        var move = new DeviceState.Move(NodePos.parse(entry.pos()), Positions.node(level, pos));
        for (var part : DeviceParts.of(level, pos, entity)) {
            var state = entry.data().section(part.section());
            if (state != null) part.importState(state, move, level.registryAccess());
            var items = entry.data().items(part.section());
            if (things && !items.isEmpty()) part.setContents(items);
        }
        entity.setChanged();
        handle.markDirty();
    }

    /**
     * A block which carries the id of a record parked in this tick or the one before, with its own block entity
     * data, was moved and not copied ({@code /clone ... move}, a mover): the settings go back to it. The things
     * came with the block, so the record's are dropped.
     */
    private boolean movedHere(ServerLevel level, BlockPos pos, DeviceHolder holder, BlockEntity entity) {
        var tick = parkedTick.get(holder.deviceId());
        if (tick == null || server.getTickCount() - tick > 1) return false;
        var entry = book.moved(holder.deviceId(), Positions.node(level, pos).toString(), kind(entity),
                holder.owner());
        if (entry == null) return false;
        parkedTick.remove(entry.id());
        handle.writeNow();
        var network = NetworkService.current();
        if (network != null && entity instanceof DeviceBlockEntity device && device.type() == DeviceType.FAX) {
            network.faxes().leftBehind(Positions.node(level, pos), true);
        }
        putBack(level, pos, entity, entry, false);
        return true;
    }

    /**
     * What the dropped item of this block entity carries, or null for a plain item. May be asked before the block
     * is removed (explosions, turtles, creative mode) or after it (mining).
     */
    public DevicePointer pointer(BlockEntity entity) {
        if (broken || !(entity instanceof DeviceHolder holder) || !(entity.getLevel() instanceof ServerLevel level)) {
            return null;
        }
        var pos = entity.getBlockPos();
        if (holder.deviceParked()) {
            var entry = holder.deviceId() == null ? null : book.get(holder.deviceId());
            return entry == null || entry.live() ? null
                    : new DevicePointer(entry.id(), entry.gen(), entry.label(), entry.contents(),
                            entry.data().storedFaxes(), entry.data().tier());
        }
        if (level.getBlockEntity(pos) != entity) return null;
        var parts = DeviceParts.of(level, pos, entity);
        if (holder.deviceId() != null) identify(level, pos, holder, entity, parts);
        if (!configured(parts) || !book.canPark(holder.owner())) return null;
        var id = identify(level, pos, holder, entity, parts);
        var record = gather(level, parts);
        return new DevicePointer(id, book.pointerGen(id), label(parts), record.hasItems(), record.storedFaxes(),
                record.tier());
    }

    /** False where the server keeps no broken devices at all: a limit of 0 in the configuration. */
    private static boolean keeps(UUID owner) {
        var limits = limits();
        return limits.maxParked() > 0 && (owner == null || limits.maxPerOwner() > 0);
    }

    /**
     * False only for a configured device which the vault has no room for: a player may not break it then. Where
     * the server keeps none at all, every device may be broken and loses its settings.
     */
    public boolean canKeep(ServerLevel level, BlockPos pos) {
        var entity = level.getBlockEntity(pos);
        if (!(entity instanceof DeviceHolder holder)) return true;
        var parts = DeviceParts.of(level, pos, entity);
        return !configured(parts) || !keeps(holder.owner()) || !broken && book.canPark(holder.owner());
    }

    /**
     * For a block entity which carries an id already: if it is a copy (/clone, a structure), it gets an id of its
     * own and is reset to a blank device; if it was moved ({@code /clone ... move}), it gets its settings back.
     * True in both cases: what the block entity itself holds of the network settings is then not to be applied.
     */
    public boolean adopt(ServerLevel level, BlockPos pos) {
        var entity = level.getBlockEntity(pos);
        if (broken || !(entity instanceof DeviceHolder holder) || holder.deviceId() == null) return false;
        var before = holder.deviceId();
        if (movedHere(level, pos, holder, entity)) return true;
        identify(level, pos, holder, entity, DeviceParts.of(level, pos, entity));
        return !before.equals(holder.deviceId());
    }

    /**
     * Gives a device which somebody owns its id now, so that a copy of its block (/clone, a structure) can be told
     * from it even before it was ever broken. Does nothing if it has one.
     */
    public void ensure(ServerLevel level, BlockPos pos) {
        var entity = level.getBlockEntity(pos);
        if (broken || !(entity instanceof DeviceHolder holder) || holder.deviceId() != null) return;
        identify(level, pos, holder, entity, List.of());
    }

    /**
     * For a block which stands although its record says it was broken: the chunk and the vault were saved at
     * different moments. The block wins. Asked when its chunk is reconciled, before a block the network does not
     * know is registered again; what is returned, if anything, puts the settings (a fax machine's stored faxes
     * among them) back afterwards. The caller then makes the id live ({@link #adopt}, which registering does too).
     * The things in slots are the block's.
     */
    public Runnable recovery(ServerLevel level, BlockPos pos) {
        var entity = level.getBlockEntity(pos);
        if (broken || !(entity instanceof DeviceHolder holder)) return null;
        findOrphan(level, pos, holder, entity);
        if (holder.deviceId() == null) return null;
        var entry = book.get(holder.deviceId());
        var at = Positions.node(level, pos);
        if (entry == null || entry.live() || entry.cleared() || entry.data() == null
                || !entry.pos().equals(at.toString()) || !entry.kind().equals(kind(entity))) {
            return null;
        }
        var data = entry.data();
        var move = new DeviceState.Move(at, at);
        return () -> {
            for (var part : DeviceParts.of(level, pos, entity)) {
                var state = data.section(part.section());
                if (state != null) part.importState(state, move, level.registryAccess());
            }
            entity.setChanged();
        };
    }

    /**
     * A block saved without an id (placed before ids were given at placement) whose record says it was broken gets
     * that id back: the record of the same place, kind and owner. A block nobody owns never takes one.
     */
    private void findOrphan(ServerLevel level, BlockPos pos, DeviceHolder holder, BlockEntity entity) {
        if (holder.deviceId() != null || holder.owner() == null) return;
        var lost = book.parkedAt(Positions.node(level, pos).toString(), kind(entity), holder.owner());
        if (lost == null) return;
        holder.setDeviceId(lost.id());
        entity.setChanged();
    }

    /** Gives the holder its id, resetting a copy. */
    private UUID identify(ServerLevel level, BlockPos pos, DeviceHolder holder, BlockEntity entity,
            List<DeviceState> parts) {
        var current = holder.deviceId();
        var found = book.identify(current, Positions.node(level, pos).toString(), kind(entity), holder.owner(),
                this::stillThere);
        if (!found.id().equals(current)) {
            holder.setDeviceId(found.id());
            entity.setChanged();
        }
        handle.markDirty();
        if (found.copy()) parts.forEach(DeviceState::reset);
        return found.id();
    }

    /** Whether a live entry's block still carries its id; true where that cannot be seen. */
    private boolean stillThere(VaultBook.Entry<DeviceRecord> entry) {
        var node = NodePos.parse(entry.pos());
        var level = server.getLevel(Positions.dimension(node));
        if (level == null || !level.isLoaded(Positions.block(node))) return true;
        return level.getBlockEntity(Positions.block(node)) instanceof DeviceHolder holder
                && entry.id().equals(holder.deviceId());
    }

    private static boolean configured(List<DeviceState> parts) {
        return parts.stream().anyMatch(part -> !part.isDefault()
                || part.contents().stream().anyMatch(stack -> !stack.isEmpty()));
    }

    private static DeviceRecord gather(ServerLevel level, List<DeviceState> parts) {
        var sections = new LinkedHashMap<String, CompoundTag>();
        var items = new LinkedHashMap<String, List<ItemStack>>();
        for (var part : parts) {
            sections.put(part.section(), part.exportState(level.registryAccess()));
            var contents = part.contents();
            if (contents.stream().anyMatch(stack -> !stack.isEmpty())) {
                items.put(part.section(), contents.stream().map(ItemStack::copy).toList());
            }
        }
        return new DeviceRecord(sections, items);
    }

    private static String label(List<DeviceState> parts) {
        var label = parts.stream().map(DeviceState::label).filter(text -> !text.isEmpty()).findFirst().orElse("");
        return label.length() > DevicePointer.MAX_LABEL ? label.substring(0, DevicePointer.MAX_LABEL) : label;
    }

    private static String kind(BlockEntity entity) {
        return BuiltInRegistries.BLOCK.getKey(entity.getBlockState().getBlock()).toString();
    }

    // ---- clearing ----

    /**
     * Factory reset of a placed device, in place: the screen's Reset and Lua's {@code factoryReset()}. The caller
     * has checked who may. {@code actor} is the player, or null for a machine; if it is not the owner, what was
     * set up is kept as a cleared record for an operator. False if there is no device here.
     *
     * @throws NetException {@code limit} if somebody else's settings should be kept and cannot be; nothing is
     *         reset then
     */
    public boolean clear(ServerLevel level, BlockPos pos, UUID actor) {
        var entity = level.getBlockEntity(pos);
        if (!(entity instanceof DeviceHolder holder)) return false;
        var parts = DeviceParts.of(level, pos, entity);
        boolean byOwner = actor != null && actor.equals(holder.owner());
        book.limits(limits());
        if (!byOwner && limits().keepClearedMillis() > 0 && keeps(holder.owner()) && parts.stream().anyMatch(part -> !part.isDefault())) {
            var kept = broken ? null : book.archive(holder.owner(), Positions.node(level, pos).toString(),
                    kind(entity), label(parts), gather(level, parts).withoutItems(), System.currentTimeMillis());
            settle();
            if (kept == null) {
                TrunklineMod.LOG.warn("Trunkline: the device at {} of {} was not reset: its settings cannot be kept "
                        + "for an operator (vault full or not readable)", Positions.node(level, pos), holder.owner());
                throw new NetException("limit", "the settings cannot be kept for the owner, so nothing was reset");
            }
            handle.markDirty();
        }
        parts.forEach(DeviceState::reset);
        entity.setChanged();
        return true;
    }

    /**
     * Clears the record or the placed device with this id (the crafting recipe, an operator). Items pointing at it
     * are void. False if there is none, or it is placed where the chunk is not loaded.
     */
    public boolean clear(UUID id, UUID actor) {
        var entry = broken ? null : book.get(id);
        if (entry == null) return false;
        if (entry.live()) {
            var node = NodePos.parse(entry.pos());
            var level = server.getLevel(Positions.dimension(node));
            return level != null && level.isLoaded(Positions.block(node))
                    && level.getBlockEntity(Positions.block(node)) instanceof DeviceHolder holder
                    && id.equals(holder.deviceId()) && clear(level, Positions.block(node), actor);
        }
        boolean done = book.clear(id, actor != null && actor.equals(entry.owner()), System.currentTimeMillis());
        settle();
        handle.markDirty();
        return done;
    }

    // ---- operators ----

    /** The parked devices, oldest first, of one owner or (null) of everybody. */
    public List<VaultBook.Entry<DeviceRecord>> list(UUID owner) {
        book.limits(limits());
        book.expire(System.currentTimeMillis());
        settle();
        return book.parked(owner);
    }

    /** One device, live or parked, or null. */
    public VaultBook.Entry<DeviceRecord> info(UUID id) {
        return book.get(id);
    }

    /**
     * The item of a parked device, made again; older items are void. A record left live by a crash counts as
     * parked if its place is loaded and the device is not there. Empty if the device is placed, or its place
     * cannot be seen.
     */
    public ItemStack give(UUID id) {
        var live = broken ? null : book.get(id);
        if (live != null && live.live() && !stillThere(live)) {
            book.lost(id, DeviceRecord.EMPTY, live.data() != null && live.data().hasItems(),
                    System.currentTimeMillis());
        }
        var entry = broken ? null : book.give(id, System.currentTimeMillis());
        if (entry == null) return ItemStack.EMPTY;
        handle.markDirty();
        var block = BuiltInRegistries.BLOCK.get(ResourceLocation.parse(entry.kind()));
        return stack(block, new DevicePointer(entry.id(), entry.gen(), entry.label(), entry.data().hasItems(),
                entry.data().storedFaxes(), entry.data().tier()));
    }

    /** The item which carries a pointer: a stack of one. */
    public static ItemStack stack(Block block, DevicePointer pointer) {
        var stack = new ItemStack(block);
        stack.set(DataComponents.MAX_STACK_SIZE, 1);
        stack.set(DevicePointer.TYPE, pointer);
        return stack;
    }

    /**
     * Takes the things out of a parked device whose item was destroyed; the record stays. They are no longer held
     * once this returns, which it does only when that is on disk; otherwise it returns nothing.
     */
    public List<ItemStack> takeContents(DevicePointer pointer) {
        var entry = broken ? null : book.get(pointer.id());
        if (entry == null || entry.live() || entry.gen() != pointer.gen() || !entry.data().hasItems()) {
            return List.of();
        }
        var out = new ArrayList<ItemStack>();
        entry.data().items().values().forEach(list -> list.forEach(stack -> {
            if (!stack.isEmpty()) out.add(stack.copy());
        }));
        var before = entry.data();
        book.emptied(entry.id(), before.withoutItems());
        if (!handle.writeNow()) {
            book.restore(entry);
            return List.of();
        }
        return out;
    }

    // ---- the file ----

    private void settle() {
        for (var erased : book.drainErased()) {
            DeviceParts.discard(server, erased);
            handle.markDirty();
        }
        book.limits(limits());
    }

    private CompoundTag snapshot() {
        // Nothing is written over a file which could not be read.
        if (broken) return null;
        var list = new ListTag();
        for (var entry : book.entries()) {
            var tag = new CompoundTag();
            tag.putUUID("id", entry.id());
            tag.putInt("gen", entry.gen());
            tag.putBoolean("live", entry.live());
            tag.putString("pos", entry.pos());
            tag.putString("kind", entry.kind());
            if (entry.owner() != null) tag.putUUID("owner", entry.owner());
            tag.putString("label", entry.label());
            tag.putBoolean("contents", entry.contents());
            tag.putBoolean("cleared", entry.cleared());
            tag.putLong("since", entry.since());
            if (entry.data() != null) tag.put("data", entry.data().save(server.registryAccess()));
            list.add(tag);
        }
        var out = new CompoundTag();
        out.put("devices", list);
        return out;
    }

    private void read(CompoundTag file) {
        for (var element : file.getList("devices", Tag.TAG_COMPOUND)) {
            var tag = (CompoundTag) element;
            book.restore(new VaultBook.Entry<>(tag.getUUID("id"), tag.getInt("gen"), tag.getBoolean("live"), tag.getString("pos"),
                    tag.getString("kind"), tag.hasUUID("owner") ? tag.getUUID("owner") : null,
                    tag.getString("label"), tag.getBoolean("contents"), tag.getBoolean("cleared"),
                    tag.getLong("since"),
                    !tag.contains("data") ? null : DeviceRecord.load(tag.getCompound("data"), server.registryAccess())));
        }
    }
}
