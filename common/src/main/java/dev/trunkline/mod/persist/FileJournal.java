package dev.trunkline.mod.persist;

import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.net.AtomicFiles;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/**
 * Records of {@code length, CRC32, NBT}, each forced to disk. A record which was being written when the server
 * died is cut off; anything else which cannot be read is copied aside before it is cut.
 *
 * <p>Owner: storage.
 */
final class FileJournal implements Journal {
    static final int MAX_RECORD = 1 << 20;
    /** Beyond this {@link #append} refuses: the owner has to fold the journal into its file. */
    static final long MAX_BYTES = 8L << 20;
    private static final int HEADER = 8;

    private final Path file;
    private final BooleanSupplier mayClear;
    private final BooleanSupplier mayAppend;
    /** The end of the last whole record, or -1 before the file has been looked at. */
    private long end = -1;

    FileJournal(Path file, BooleanSupplier mayClear, BooleanSupplier mayAppend) {
        this.file = file;
        this.mayClear = mayClear;
        this.mayAppend = mayAppend;
    }

    @Override
    public boolean append(CompoundTag entry) {
        if (!mayAppend.getAsBoolean()) return false;
        try {
            if (end < 0) scan();
            var bytes = new ByteArrayOutputStream();
            NbtIo.write(entry, new DataOutputStream(bytes));
            var payload = bytes.toByteArray();
            if (payload.length > MAX_RECORD || end + HEADER + payload.length > MAX_BYTES) return false;
            var crc = new CRC32();
            crc.update(payload);
            var record = ByteBuffer.allocate(HEADER + payload.length);
            record.putInt(payload.length).putInt((int) crc.getValue()).put(payload).flip();
            Files.createDirectories(file.getParent());
            boolean created = !Files.exists(file);
            try (var channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                channel.truncate(end);
                long at = end;
                try {
                    while (record.hasRemaining()) at += channel.write(record, at);
                    channel.force(true);
                } catch (IOException e) {
                    // Half a record must not stay in front of the next one.
                    channel.truncate(end);
                    throw e;
                }
                end = at;
            }
            if (created) AtomicFiles.forceDirectory(file);
            return true;
        } catch (IOException e) {
            TrunklineMod.LOG.error("Trunkline could not add to {}", file, e);
            return false;
        }
    }

    @Override
    public List<CompoundTag> replay() {
        try {
            return scan();
        } catch (IOException e) {
            throw new WorldStore.Unreadable("cannot read " + file + ": " + e.getMessage());
        }
    }

    /** Reads every whole record and cuts off what follows the last one. */
    private List<CompoundTag> scan() throws IOException {
        var out = new ArrayList<CompoundTag>();
        if (!Files.exists(file)) {
            end = 0;
            return out;
        }
        var all = ByteBuffer.wrap(Files.readAllBytes(file));
        int good = 0;
        boolean torn = false;
        while (all.hasRemaining()) {
            if (all.remaining() < HEADER) {
                torn = true;
                break;
            }
            int length = all.getInt();
            int sum = all.getInt();
            if (length <= 0 || length > MAX_RECORD) break;
            if (length > all.remaining()) {
                torn = true;
                break;
            }
            var payload = new byte[length];
            all.get(payload);
            var crc = new CRC32();
            crc.update(payload);
            if ((int) crc.getValue() != sum) {
                // The last record may have been only partly on disk; one with others after it was damaged.
                torn = !all.hasRemaining();
                break;
            }
            try {
                out.add(NbtIo.read(new DataInputStream(new ByteArrayInputStream(payload)),
                        NbtAccounter.unlimitedHeap()));
            } catch (IOException | RuntimeException e) {
                break;
            }
            good = all.position();
        }
        if (good < all.limit()) {
            if (torn) {
                TrunklineMod.LOG.warn("Trunkline: dropped an unfinished last entry of {}", file);
            } else {
                TrunklineMod.LOG.error("Trunkline: {} is damaged; a copy is kept as {}", file,
                        AtomicFiles.keepAside(file));
            }
            try (var channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
                channel.truncate(good);
                channel.force(true);
            }
        }
        end = good;
        return out;
    }

    @Override
    public boolean clear() {
        if (!mayClear.getAsBoolean()) return false;
        try {
            Files.deleteIfExists(file);
            AtomicFiles.forceDirectory(file);
            end = 0;
            return true;
        } catch (IOException e) {
            TrunklineMod.LOG.error("Trunkline could not clear {}", file, e);
            return false;
        }
    }

    @Override
    public long bytes() {
        try {
            return Files.exists(file) ? Files.size(file) : 0;
        } catch (IOException e) {
            return 0;
        }
    }
}
