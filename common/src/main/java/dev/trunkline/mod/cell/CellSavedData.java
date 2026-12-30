package dev.trunkline.mod.cell;

import dev.trunkline.core.engine.Stats;
import dev.trunkline.core.persist.Migrations;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.net.TreeNbt;
import dev.trunkline.mod.persist.EarlierSave;
import dev.trunkline.mod.persist.Handle;
import dev.trunkline.mod.persist.StorageClass;
import dev.trunkline.mod.persist.WorldStore;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * The cellphones of a world, in {@code data/trunkline/phones/00.dat} to {@code 3f.dat}. It is registered as
 * SavedData only to hear of world saves: then the shards which changed are handed to {@link WorldStore}. A file which
 * cannot be used is left alone: if it is of an earlier or a newer version cellphones stay off; if it is one damaged
 * shard without a backup, only its phones do.
 */
public final class CellSavedData extends SavedData {
    static final String NAME = "trunkline_cellphones";

    /** Null if the stored data cannot be used. */
    private final PhoneDirectory directory;
    private final Handle[] shards = new Handle[PhoneDirectory.SHARDS];

    private WorldStore store;

    private CellSavedData(PhoneDirectory directory) {
        this.directory = directory;
    }

    static CellSavedData get(MinecraftServer server) {
        var store = WorldStore.get(server);
        var data = store.attachment(NAME, () -> {
            var opened = open(store);
            if (opened.directory != null) {
                Stats.shared().register("phones", () -> List.of(new Stats.Gauge("phones.stored",
                        opened.directory.size(), PhoneDirectory.MAX_PHONES, "count")));
            }
            return opened;
        });
        server.overworld().getDataStorage().set(NAME, data);
        return data;
    }

    static String file(int shard) {
        return String.format(Locale.ROOT, "phones/%02x", shard);
    }

    /** Reads the shards of a store. */
    static CellSavedData open(WorldStore store) {
        var data = new CellSavedData(new PhoneDirectory());
        data.prepare(store);
        for (int i = 0; i < PhoneDirectory.SHARDS; i++) {
            var name = file(i);
            var earlier = new boolean[1];
            try {
                var stored = data.shards[i].load(tag -> {
                    var tree = TreeNbt.read(tag);
                    if (Migrations.earlier(tree)) {
                        earlier[0] = true;
                        throw new WorldStore.Unreadable(name + " is of an earlier version", true);
                    }
                    if (PhoneDirectory.newer(tree)) throw new WorldStore.Unreadable(name + " is newer", true);
                    PhoneDirectory.load(tree);
                });
                if (stored != null) {
                    data.directory.add(TreeNbt.read(stored));
                    data.shards[i].holds(stored);
                }
            } catch (WorldStore.Unreadable e) {
                if (earlier[0]) {
                    EarlierSave.found(store);
                    return new CellSavedData(null);
                }
                if (e.newer()) {
                    TrunklineMod.LOG.error("Trunkline: data/trunkline/{} was written by a newer version. It is left "
                            + "untouched and cellphones are off.", name, e);
                    return new CellSavedData(null);
                }
                TrunklineMod.LOG.error("Trunkline: data/trunkline/{} cannot be used and is left untouched. The "
                        + "phones kept in it are off.", name, e);
                data.directory.unusable(i);
            } catch (RuntimeException e) {
                TrunklineMod.LOG.error("Trunkline: data/trunkline/{} does not fit the others and is left untouched. "
                        + "The phones kept in it are off.", name, e);
                data.directory.unusable(i);
            }
        }
        return data;
    }

    private void prepare(WorldStore store) {
        this.store = store;
        directory.room(() -> store.admits(StorageClass.OWNED_NEW));
        for (int i = 0; i < PhoneDirectory.SHARDS; i++) {
            int shard = i;
            shards[i] = store.register(file(i), () -> tag(shard));
        }
    }

    private static CellSavedData shards(WorldStore store) {
        var data = new CellSavedData(new PhoneDirectory());
        data.prepare(store);
        for (int i = 0; i < PhoneDirectory.SHARDS; i++) {
            var name = file(i);
            try {
                var stored = data.shards[i].load(tag -> {
                    var tree = TreeNbt.read(tag);
                    if (PhoneDirectory.newer(tree)) throw new WorldStore.Unreadable(name + " is newer", true);
                    PhoneDirectory.load(tree);
                });
                if (stored != null) {
                    data.directory.add(TreeNbt.read(stored));
                    data.shards[i].holds(stored);
                }
            } catch (WorldStore.Unreadable e) {
                if (e.newer()) {
                    TrunklineMod.LOG.error("Trunkline: data/trunkline/{} was written by a newer version. It is left "
                            + "untouched and cellphones are off.", name, e);
                    return new CellSavedData(null);
                }
                TrunklineMod.LOG.error("Trunkline: data/trunkline/{} cannot be used and is left untouched. The "
                        + "phones kept in it are off.", name, e);
                data.directory.unusable(i);
            } catch (RuntimeException e) {
                TrunklineMod.LOG.error("Trunkline: data/trunkline/{} does not fit the others and is left untouched. "
                        + "The phones kept in it are off.", name, e);
                data.directory.unusable(i);
            }
        }
        return data;
    }

    private CompoundTag tag(int shard) {
        return TreeNbt.write(directory.save(shard));
    }

    PhoneDirectory directory() {
        return directory;
    }

    /**
     * History and counters change all the time, so each world save compares what there is with what is stored.
     * Only the copy of the phones is taken here; the writer thread does the rest.
     */
    void saveShards() {
        if (directory == null) return;
        for (int i = 0; i < PhoneDirectory.SHARDS; i++) {
            if (!directory.usable(i)) continue;
            var tree = directory.snapshot(i);
            // No file is made for a shard which never had a phone.
            if (tree.getTrees("phones").isEmpty() && !Files.exists(store.directory().resolve(file(i) + ".dat"))) {
                continue;
            }
            shards[i].writeChanged(() -> TreeNbt.write(tree));
        }
    }

    /** A world save. Nothing is written to the SavedData file itself. */
    @Override
    public void save(File file, HolderLookup.Provider registries) {
        saveShards();
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        return tag;
    }
}
