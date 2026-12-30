package dev.trunkline.mod.fax;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;

/** Fax files held in memory: what was written now is there at once, what was only marked waits for flush. */
final class MemoryShelf implements FaxShelf {
    final Map<String, CompoundTag> files = new LinkedHashMap<>();
    final Map<String, Supplier<CompoundTag>> dirty = new LinkedHashMap<>();
    boolean broken;
    boolean room = true;
    int writes;

    @Override
    public List<String> names() {
        return new ArrayList<>(files.keySet());
    }

    @Override
    public CompoundTag load(String name) {
        var tag = files.get(name);
        return tag == null ? null : tag.copy();
    }

    @Override
    public boolean writeNow(String name, Supplier<CompoundTag> snapshot) {
        if (broken) return false;
        writes++;
        dirty.remove(name);
        files.put(name, snapshot.get().copy());
        return true;
    }

    @Override
    public void markDirty(String name, Supplier<CompoundTag> snapshot) {
        dirty.put(name, snapshot);
    }

    @Override
    public void delete(String name) {
        dirty.remove(name);
        files.remove(name);
    }

    @Override
    public boolean admitsNew() {
        return room;
    }

    void flush() {
        for (var name : List.copyOf(dirty.keySet())) writeNow(name, dirty.get(name));
    }
}
