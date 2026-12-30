package dev.trunkline.mod.persist;

import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;

/**
 * One stored file of {@link WorldStore}. All calls on the server thread.
 *
 * <p>Owner: storage.
 */
public interface Handle {
    /** The content changed; a snapshot is taken and written soon by the writer thread. */
    void markDirty();

    /**
     * Writes now and returns only when it is on disk; true means it is. For what must be saved before it is
     * acknowledged, or before items or money move.
     */
    boolean writeNow();

    /**
     * Writes soon on the writer thread without waiting; {@code done} is told on the server thread, at a later
     * tick, whether it is on disk. For what is acknowledged afterwards, where nothing waits for the answer.
     */
    default void writeBehind(java.util.function.Consumer<Boolean> done) {
        done.accept(writeNow());
    }

    /** What the file holds now, as read or decided by the caller, so that {@link #writeChanged} can leave it. */
    default void holds(CompoundTag data) {
    }

    /**
     * Soon, on the writer thread: makes the content with {@code data} and writes it unless the file holds it
     * already. {@code data} must use nothing the server thread may still change.
     */
    default void writeChanged(Supplier<CompoundTag> data) {
        markDirty();
    }

    /**
     * What was stored, or null if nothing ever was. A damaged file is set aside and its backup used; if neither
     * can be used, or the file is from a newer version, this throws {@link WorldStore.Unreadable} and the file is
     * left alone. It never answers with empty data instead.
     */
    CompoundTag load();

    /**
     * As {@link #load}, but what {@code check} rejects with an exception counts as damaged, so that the backup is
     * tried. A {@link WorldStore.Unreadable} thrown by {@code check} (data of a newer version) is passed on and
     * nothing is touched.
     */
    default CompoundTag load(java.util.function.Consumer<CompoundTag> check) {
        var tag = load();
        if (tag != null) check.accept(tag);
        return tag;
    }

    /** Removes the file and its backup (a book or shard with nothing left to keep). */
    boolean delete();

    /** The journal beside this file. */
    Journal journal();
}
