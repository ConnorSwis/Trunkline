package dev.trunkline.mod.persist;

import java.util.List;
import net.minecraft.nbt.CompoundTag;

/**
 * An append-only file beside a stored file, for changes too frequent to rewrite it. Folded into the file by the
 * owner: it writes the file ({@link Handle#writeNow}) and then clears the journal. Server thread only.
 *
 * <p>Owner: storage.
 */
public interface Journal {
    /** Appends and forces to disk; true means the entry survives a crash. */
    boolean append(CompoundTag entry);

    /** The entries since the last {@link #clear}, oldest first; a torn last entry is dropped. */
    List<CompoundTag> replay();

    boolean clear();

    long bytes();
}
