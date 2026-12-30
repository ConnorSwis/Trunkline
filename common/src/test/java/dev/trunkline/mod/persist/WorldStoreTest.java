package dev.trunkline.mod.persist;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.mod.net.AtomicFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldStoreTest {
    @TempDir
    Path dir;
    private WorldStore store;
    private int value = 1;

    @BeforeAll
    static void version() {
        SharedConstants.tryDetectVersion();
    }

    @BeforeEach
    void open() {
        store = WorldStore.open(dir);
    }

    @AfterEach
    void close() {
        store.close();
    }

    private Handle handle(String name) {
        return store.register(name, () -> tag(value));
    }

    private static CompoundTag tag(int value) {
        var out = new CompoundTag();
        out.putInt("v", value);
        return out;
    }

    private void reopen() {
        store.close();
        store = WorldStore.open(dir);
    }

    @Test
    void nothingStoredIsNullAndAChangeIsWrittenByFlush() {
        var handle = handle("world");
        assertNull(handle.load());
        handle.markDirty();
        value = 2;
        store.flush();
        reopen();
        assertEquals(tag(2), handle("world").load(), "the snapshot is taken when it is written");
        assertFalse(Files.exists(dir.resolve("world.dat.tmp")));
    }

    @Test
    void aFileOutsideTheFolderIsOnDiskWhenWriteNowSaysSo() throws IOException {
        var file = dir.resolve("outside.dat");
        var wrapped = new CompoundTag();
        wrapped.put("data", tag(7));
        assertTrue(store.writeNow(file, wrapped, true));
        assertEquals(tag(7), NbtIo.readCompressed(file, net.minecraft.nbt.NbtAccounter.unlimitedHeap()).getCompound("data"));
        Files.createDirectory(dir.resolve("taken.dat"));
        Files.createFile(dir.resolve("taken.dat/held"));
        assertFalse(store.writeNow(dir.resolve("taken.dat"), wrapped, false), "it says so when it cannot");
    }

    @Test
    void thePreviousFileIsKeptAndADamagedOneIsSetAside() throws IOException {
        var handle = handle("fax/0a");
        assertTrue(handle.writeNow());
        value = 2;
        assertTrue(handle.writeNow());
        var file = dir.resolve("fax/0a.dat");
        var backup = Files.readAllBytes(AtomicFiles.backup(file));
        var junk = "junk".getBytes(StandardCharsets.UTF_8);
        Files.write(file, junk);
        reopen();
        var again = handle("fax/0a");
        assertEquals(tag(1), again.load());
        assertArrayEquals(junk, Files.readAllBytes(dir.resolve("fax/0a.dat.damaged")));
        assertArrayEquals(backup, Files.readAllBytes(AtomicFiles.backup(file)), "the backup stays good");
    }

    @Test
    void aFileWithoutAGoodBackupIsNeverOverwritten() throws IOException {
        var file = dir.resolve("world.dat");
        var junk = "junk".getBytes(StandardCharsets.UTF_8);
        Files.write(file, junk);
        var handle = handle("world");
        var failure = assertThrows(WorldStore.Unreadable.class, handle::load);
        assertFalse(failure.newer());
        handle.markDirty();
        assertFalse(handle.writeNow());
        assertFalse(handle.delete());
        store.flush();
        assertArrayEquals(junk, Files.readAllBytes(file));
    }

    @Test
    void aNewerFormatIsLeftUntouchedEvenWithAnOlderBackup() throws IOException {
        var handle = handle("world");
        assertTrue(handle.writeNow());
        assertTrue(handle.writeNow());
        var newer = new CompoundTag();
        newer.putInt("format", WorldStore.FORMAT + 1);
        newer.put("data", tag(9));
        var file = dir.resolve("world.dat");
        NbtIo.writeCompressed(newer, file);
        var bytes = Files.readAllBytes(file);
        reopen();
        var again = handle("world");
        assertTrue(assertThrows(WorldStore.Unreadable.class, again::load).newer());
        assertFalse(again.writeNow());
        assertArrayEquals(bytes, Files.readAllBytes(file));
        reopen();
        assertFalse(handle("world").writeNow(), "not even without having read it");
        assertArrayEquals(bytes, Files.readAllBytes(file));
    }

    @Test
    void rejectedContentFallsBackToTheBackup() {
        var handle = handle("world");
        assertTrue(handle.writeNow());
        value = 2;
        assertTrue(handle.writeNow());
        var loaded = handle.load(tag -> {
            if (tag.getInt("v") == 2) throw new IllegalStateException("bad");
        });
        assertEquals(tag(1), loaded);
    }

    @Test
    void aBadFileNeverReplacesTheBackupWhenWrittenWithoutReading() throws IOException {
        var handle = handle("world");
        assertTrue(handle.writeNow());
        assertTrue(handle.writeNow());
        var file = dir.resolve("world.dat");
        var backup = Files.readAllBytes(AtomicFiles.backup(file));
        Files.write(file, new byte[] {1, 2, 3});
        reopen();
        value = 5;
        assertTrue(handle("world").writeNow());
        assertArrayEquals(backup, Files.readAllBytes(AtomicFiles.backup(file)));
    }

    @Test
    void listAndDelete() {
        handle("fax/aa").writeNow();
        handle("fax/bb").markDirty();
        assertEquals(List.of("aa", "bb"), store.list("fax"));
        store.flush();
        assertTrue(handle("fax/aa").delete());
        assertEquals(List.of("bb"), store.list("fax"));
        assertThrows(IllegalArgumentException.class, () -> handle("../x"));
    }

    @Test
    void aFailedWriteKeepsTheOldFileAndStaysToBeWritten() throws IOException {
        var handle = handle("world");
        assertTrue(handle.writeNow());
        // A folder where the temporary file goes: the write cannot succeed.
        var blocker = dir.resolve("world.dat.tmp");
        Files.createDirectories(blocker.resolve("x"));
        value = 2;
        assertFalse(handle.writeNow());
        assertEquals(tag(1), handle.load());
        Files.delete(blocker.resolve("x"));
        Files.delete(blocker);
        store.flush();
        assertEquals(tag(2), handle.load());
    }

    @Test
    void belowTheReserveOnlyNewThingsAreRefused() {
        store.spaceSource(() -> 100L * 1024 * 1024);
        store.configure(256, true);
        assertFalse(store.admits(StorageClass.OWNED_NEW));
        assertFalse(store.admits(StorageClass.DISPOSABLE));
        assertTrue(store.admits(StorageClass.OWNED_UPDATE));
        assertTrue(handle("world").writeNow(), "what exists is still written");
        store.configure(0, true);
        assertTrue(store.admits(StorageClass.OWNED_NEW));
    }

    @Test
    void withoutTheThreadEverythingStillWorks() {
        store.configure(0, false);
        var handle = handle("world");
        assertTrue(handle.writeNow());
        value = 3;
        handle.markDirty();
        store.flush();
        assertEquals(tag(3), handle.load());
    }

    @Test
    void theJournalKeepsWholeEntriesAndDropsATornOne() throws IOException {
        var journal = handle("credentials").journal();
        assertTrue(journal.append(tag(1)));
        assertTrue(journal.append(tag(2)));
        long whole = journal.bytes();
        var file = dir.resolve("credentials.journal");
        Files.write(file, new byte[] {0, 0, 0, 50, 1, 2, 3, 4, 9}, StandardOpenOption.APPEND);
        reopen();
        journal = handle("credentials").journal();
        assertEquals(List.of(tag(1), tag(2)), journal.replay());
        assertEquals(whole, journal.bytes());
        assertFalse(Files.exists(dir.resolve("credentials.journal.damaged")));
        assertTrue(journal.append(tag(3)));
        assertEquals(3, journal.replay().size());
    }

    @Test
    void aDamagedEntryInTheMiddleIsCopiedAsideBeforeTheCut() throws IOException {
        var journal = handle("credentials").journal();
        assertTrue(journal.append(tag(1)));
        long first = journal.bytes();
        assertTrue(journal.append(tag(2)));
        assertTrue(journal.append(tag(3)));
        var file = dir.resolve("credentials.journal");
        var bytes = Files.readAllBytes(file);
        bytes[(int) first + 10] ^= 1;
        Files.write(file, bytes);
        assertEquals(List.of(tag(1)), journal.replay());
        assertArrayEquals(bytes, Files.readAllBytes(dir.resolve("credentials.journal.damaged")));
    }

    @Test
    void theJournalIsClearedOnlyOnceTheFileHoldsIt() {
        var handle = handle("credentials");
        var journal = handle.journal();
        assertTrue(journal.append(tag(1)));
        handle.markDirty();
        assertFalse(journal.clear(), "the file is not written yet");
        assertTrue(handle.writeNow());
        assertTrue(journal.clear());
        assertEquals(0, journal.bytes());
        assertTrue(journal.replay().isEmpty());
    }

    @Test
    void changedContentIsMadeAndComparedOnTheWriterThread() throws Exception {
        var handle = handle("phones/00");
        var thread = new java.util.concurrent.atomic.AtomicReference<Thread>();
        handle.writeChanged(() -> {
            thread.set(Thread.currentThread());
            return tag(5);
        });
        store.flush();
        assertFalse(thread.get() == Thread.currentThread(), "made on the writer thread");
        var file = dir.resolve("phones/00.dat");
        var stamp = Files.getLastModifiedTime(file);
        handle.writeChanged(() -> tag(5));
        store.flush();
        assertFalse(Files.exists(dir.resolve("phones/00.dat.bak")), "the same content is left alone");
        assertEquals(stamp, Files.getLastModifiedTime(file));
        // A write of another kind in between is what the next one is compared with.
        value = 6;
        assertTrue(handle.writeNow());
        handle.writeChanged(() -> tag(5));
        store.flush();
        reopen();
        var again = handle("phones/00");
        assertEquals(tag(5), again.load());
        again.holds(tag(5));
        var backup = Files.readAllBytes(dir.resolve("phones/00.dat.bak"));
        again.writeChanged(() -> tag(5));
        store.flush();
        assertArrayEquals(backup, Files.readAllBytes(dir.resolve("phones/00.dat.bak")));
    }
}
