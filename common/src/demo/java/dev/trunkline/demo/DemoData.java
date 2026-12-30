package dev.trunkline.demo;

import dev.trunkline.mod.net.AtomicFiles;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.LevelResource;

/** data/trunkline_demo.dat: what the demonstration placed, so that it can be reported on and removed. */
public final class DemoData extends SavedData {
    private static final String NAME = "trunkline_demo";

    record Placed(BlockPos pos, String block) {
    }

    String dimension;
    BlockPos origin;
    String north;
    String south;
    /** Names which a demonstration of an earlier version registered; kept so that removing it releases them. */
    String bank = "";
    String shop = "";
    String net = "";
    /** The town's library (members, desk, handbook); empty in a demonstration built before 1.3. */
    String town = "";
    final List<Placed> blocks = new ArrayList<>();
    /** Station name to computer id. */
    final Map<String, Integer> computers = new LinkedHashMap<>();
    /** Passwords of the demonstration's accounts and routers. */
    final Map<String, String> passwords = new LinkedHashMap<>();

    boolean built() {
        return origin != null;
    }

    void clear() {
        dimension = null;
        origin = null;
        north = null;
        south = null;
        bank = shop = net = town = "";
        blocks.clear();
        computers.clear();
        passwords.clear();
        setDirty();
    }

    static DemoData of(MinecraftServer server) {
        var storage = server.overworld().getDataStorage();
        var factory = new SavedData.Factory<>(DemoData::new, (tag, registries) -> load(tag), null);
        var data = storage.get(factory, NAME);
        if (data != null) return data;
        var file = server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(NAME + ".dat");
        var previous = AtomicFiles.read(AtomicFiles.backup(file));
        if (previous == null) return storage.computeIfAbsent(factory, NAME);
        if (Files.exists(file)) {
            try {
                AtomicFiles.keepAside(file);
            } catch (IOException e) {
                throw new UncheckedIOException(e); // never write over a file which could not be copied
            }
        }
        data = load(previous);
        data.fileReadable = false;
        storage.set(NAME, data);
        return data;
    }

    /** False while the file on disk could not be read: it must not replace the backup. */
    private boolean fileReadable = true;

    @Override
    public void save(File file, HolderLookup.Provider registries) {
        if (!isDirty()) return;
        if (AtomicFiles.save(this, file.toPath(), registries, fileReadable)) {
            fileReadable = true;
            setDirty(false);
        }
    }

    private static DemoData load(CompoundTag tag) {
        var data = new DemoData();
        if (!tag.contains("origin")) return data;
        data.dimension = tag.getString("dimension");
        data.origin = BlockPos.of(tag.getLong("origin"));
        data.north = tag.getString("north");
        data.south = tag.getString("south");
        data.bank = tag.getString("bank");
        data.shop = tag.getString("shop");
        data.net = tag.getString("net");
        data.town = tag.getString("town");
        for (var element : tag.getList("blocks", Tag.TAG_COMPOUND)) {
            var block = (CompoundTag) element;
            data.blocks.add(new Placed(BlockPos.of(block.getLong("pos")), block.getString("block")));
        }
        var computers = tag.getList("computers", Tag.TAG_COMPOUND);
        for (var element : computers) {
            var computer = (CompoundTag) element;
            data.computers.put(computer.getString("name"), computer.getInt("id"));
        }
        var passwords = tag.getCompound("passwords");
        for (var key : passwords.getAllKeys()) data.passwords.put(key, passwords.getString(key));
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        if (!built()) return tag;
        tag.putString("dimension", dimension);
        tag.putLong("origin", origin.asLong());
        tag.putString("north", north);
        tag.putString("south", south);
        tag.putString("bank", bank);
        tag.putString("shop", shop);
        tag.putString("net", net);
        tag.putString("town", town);
        var list = new ListTag();
        for (var placed : blocks) {
            var block = new CompoundTag();
            block.putLong("pos", placed.pos().asLong());
            block.putString("block", placed.block());
            list.add(block);
        }
        tag.put("blocks", list);
        var ids = new ListTag();
        computers.forEach((name, id) -> {
            var computer = new CompoundTag();
            computer.putString("name", name);
            computer.putInt("id", id);
            ids.add(computer);
        });
        tag.put("computers", ids);
        var secrets = new CompoundTag();
        passwords.forEach(secrets::putString);
        tag.put("passwords", secrets);
        return tag;
    }
}
