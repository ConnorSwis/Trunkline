package dev.trunkline.mod.fax;

import java.util.List;
import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;

/** Where the fax books are kept: one file a name. The server's is the world store. Server thread only. */
interface FaxShelf {
    /** The names which have a file. */
    List<String> names();

    /** What is stored under a name, or null. Throws if the file exists and cannot be used. */
    CompoundTag load(String name);

    /** Writes now; true once it is on disk. */
    boolean writeNow(String name, Supplier<CompoundTag> snapshot);

    /** Writes soon. */
    void markDirty(String name, Supplier<CompoundTag> snapshot);

    void delete(String name);

    /** False below the disk reserve: nothing new is taken then. */
    boolean admitsNew();
}
