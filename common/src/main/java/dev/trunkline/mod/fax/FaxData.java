package dev.trunkline.mod.fax;

import dev.trunkline.core.engine.Stats;
import dev.trunkline.mod.TrunklineConfig;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.persist.StorageClass;
import dev.trunkline.mod.persist.WorldStore;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;

/**
 * The fax library of a server: one file a book in {@code data/trunkline/fax/}, written only when that book
 * changes. A fax which arrives is on disk before it counts as taken. Server thread only.
 */
public final class FaxData {
    private static FaxData current;

    private final MinecraftServer server;
    private final FaxLibrary library;
    private final FaxShelf shelf;

    private FaxData(MinecraftServer server) {
        this.server = server;
        var store = WorldStore.get(server);
        shelf = new StoreShelf(store);
        var service = NetworkService.current();
        var limits = service != null && service.server() == server ? service.config().fax : new TrunklineConfig.Fax();
        library = new FaxLibrary(shelf, limits);
        library.load();
        Stats.shared().register("fax", library::gauges);
    }

    public static FaxData get(MinecraftServer server) {
        if (current == null || current.server != server) current = new FaxData(server);
        return current;
    }

    /** Releases the books of a server which has stopped; the store has already written them. */
    public static void stop(MinecraftServer server) {
        if (current != null && current.server == server) {
            Stats.shared().unregister("fax");
            current = null;
        }
    }

    public FaxLibrary library() {
        return library;
    }

    /** What the file of one book holds now, or an empty tag; for tests. */
    public CompoundTag onDisk(String key) {
        var tag = shelf.load(FaxLibrary.name(key));
        return tag == null ? new CompoundTag() : tag.getCompound("book");
    }

    private static final class StoreShelf implements FaxShelf {
        private final WorldStore store;
        private final Map<String, dev.trunkline.mod.persist.Handle> handles = new HashMap<>();

        StoreShelf(WorldStore store) {
            this.store = store;
        }

        private dev.trunkline.mod.persist.Handle handle(String name, Supplier<CompoundTag> snapshot) {
            var handle = handles.get(name);
            if (handle == null) handles.put(name, handle = store.register("fax/" + name, snapshot));
            return handle;
        }

        @Override
        public List<String> names() {
            return new ArrayList<>(store.list("fax"));
        }

        @Override
        public CompoundTag load(String name) {
            // Registering again would replace the snapshot of a write which is still waiting.
            return handle(name, CompoundTag::new).load();
        }

        @Override
        public boolean writeNow(String name, Supplier<CompoundTag> snapshot) {
            try {
                handles.put(name, store.register("fax/" + name, snapshot));
                return handles.get(name).writeNow();
            } catch (RuntimeException e) {
                TrunklineMod.LOG.error("Trunkline could not write the fax file {}", name, e);
                return false;
            }
        }

        @Override
        public void markDirty(String name, Supplier<CompoundTag> snapshot) {
            handles.put(name, store.register("fax/" + name, snapshot));
            handles.get(name).markDirty();
        }

        @Override
        public void delete(String name) {
            handle(name, CompoundTag::new).delete();
            handles.remove(name);
        }

        @Override
        public boolean admitsNew() {
            return store.admits(StorageClass.OWNED_NEW);
        }
    }
}
