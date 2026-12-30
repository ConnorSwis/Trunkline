package dev.trunkline.mod.net;

import dev.trunkline.mod.TrunklineMod;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * World data which survives being killed while it is written. Vanilla rewrites a SavedData file in place; this
 * writes beside it and moves the finished file over it, keeping the previous one as {@code .bak}.
 */
public final class AtomicFiles {
    private AtomicFiles() {
    }

    public static Path backup(Path file) {
        return file.resolveSibling(file.getFileName() + ".bak");
    }

    /**
     * Copies a file which cannot be read to {@code .damaged} (numbered if there is one already) before anything
     * may write over it, so that it can still be examined or repaired. A copy of the same bytes which is already
     * there is used instead of making another. Returns the copy.
     */
    public static Path keepAside(Path file) throws IOException {
        var copy = file.resolveSibling(file.getFileName() + ".damaged");
        for (int i = 2; Files.exists(copy); i++) {
            if (Files.mismatch(copy, file) == -1) return copy;
            copy = file.resolveSibling(file.getFileName() + ".damaged-" + i);
        }
        return Files.copy(file, copy);
    }

    /**
     * Writes {@code wrapped} beside {@code file}, forces it to disk and moves it over the file, so that a crash
     * leaves the old or the new one. With {@code keepPrevious} the old one stays as {@code .bak}; the backup is
     * replaced by a rename, never written into. If anything fails the old files are untouched and no temporary
     * file stays.
     */
    public static void write(CompoundTag wrapped, Path file, boolean keepPrevious) throws IOException {
        var next = file.resolveSibling(file.getFileName() + ".tmp");
        boolean moved = false;
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            NbtIo.writeCompressed(wrapped, next);
            force(next);
            if (keepPrevious && Files.exists(file)) rotate(file);
            Files.move(next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            moved = true;
            forceDirectory(file);
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(next);
                } catch (IOException e) {
                    TrunklineMod.LOG.warn("Trunkline could not remove {}", next, e);
                }
            }
        }
    }

    /** Makes {@code file} the backup too: a hard link, or a forced copy where there are none, then a rename. */
    private static void rotate(Path file) throws IOException {
        var spare = file.resolveSibling(file.getFileName() + ".bak.tmp");
        Files.deleteIfExists(spare);
        try {
            try {
                Files.createLink(spare, file);
            } catch (IOException | UnsupportedOperationException | SecurityException e) {
                Files.copy(file, spare, StandardCopyOption.REPLACE_EXISTING);
                force(spare);
            }
            Files.move(spare, backup(file), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            // Also what a rename between two links to one file leaves behind.
            Files.deleteIfExists(spare);
        }
    }

    public static void force(Path file) throws IOException {
        try (var channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    /** Best effort: some systems cannot open a directory, and then the rename is as durable as they make it. */
    public static void forceDirectory(Path file) {
        var parent = file.toAbsolutePath().getParent();
        try (var channel = FileChannel.open(parent, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException | RuntimeException e) {
            TrunklineMod.LOG.debug("Trunkline could not force the directory {}", parent, e);
        }
    }

    /**
     * What {@code SavedData.save(File, ..)} does, safely. {@code keepPrevious} is false while the file on disk is
     * known to be unreadable, so that it never replaces a good backup. Returns whether it was written.
     */
    public static boolean save(SavedData data, Path file, HolderLookup.Provider registries, boolean keepPrevious) {
        var tag = new CompoundTag();
        tag.put("data", data.save(new CompoundTag(), registries));
        NbtUtils.addCurrentDataVersion(tag);
        try {
            write(tag, file, keepPrevious);
            return true;
        } catch (IOException e) {
            TrunklineMod.LOG.error("Trunkline could not save {}; the previous file is still there", file, e);
            return false;
        }
    }

    /** The data of a file written by {@link #save}, or null if there is none that can be read. */
    public static CompoundTag read(Path file) {
        if (!Files.isRegularFile(file)) return null;
        try {
            var tag = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            return tag.contains("data") ? tag.getCompound("data") : null;
        } catch (IOException | RuntimeException e) {
            TrunklineMod.LOG.error("Trunkline cannot read {}", file, e);
            return null;
        }
    }
}
