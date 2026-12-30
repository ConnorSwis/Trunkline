package dev.trunkline.mod.fax;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.fax.ReceivedFax;
import dev.trunkline.mod.TrunklineConfig;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FaxLibraryTest {
    private final MemoryShelf shelf = new MemoryShelf();
    private final TrunklineConfig.Fax limits = new TrunklineConfig.Fax();
    private final String key = FaxLibrary.key(new UUID(1, 2));

    private FaxLibrary library() {
        var library = new FaxLibrary(shelf, limits);
        library.clock(() -> 5000);
        library.load();
        return library;
    }

    private static ReceivedFax fax(String id, String text) {
        return new ReceivedFax(id, "201@a.craft", "200@a.craft", new FaxDocument("T", List.of(text)), 0, 0, false);
    }

    @Test
    void anArrivalIsOnDiskBeforeItCounts() {
        var inbox = library().inbox(key, 4);
        assertTrue(inbox.store(fax("one", "hello")));
        assertEquals(1, library().find(key).received().size());
        shelf.broken = true;
        var other = library();
        assertFalse(other.inbox(key, 4).store(fax("two", "again")));
        assertEquals(1, other.find(key).received().size());
    }

    @Test
    void aBookSetAsideIsNotTheNextMachinesAndIsNeverLost() {
        var block = "block minecraft:overworld 1 2 3";
        var library = library();
        library.inbox(block, 4).store(fax("one", "hello"));
        // The disk is full: the old file stays until the new one is written.
        shelf.broken = true;
        library.setAside(block);
        assertNull(library.find(block));
        assertEquals(1, shelf.files.size());
        assertThrows(NetException.class, () -> library.book(block, 4), "the old file would be written over");
        shelf.broken = false;
        assertTrue(library.book(block, 4).received().isEmpty(), "a new machine starts blank");
        var again = library();
        assertTrue(again.find(block).received().isEmpty());
        var kept = again.keys().stream().filter(each -> each.startsWith("kept ")).toList();
        assertEquals(1, kept.size());
        assertEquals(1, again.find(kept.getFirst()).received().size());
    }

    @Test
    void aRestoredBookNeverWritesOverFaxesNotYetSaved() {
        var block = "block minecraft:overworld 1 2 3";
        var other = "block minecraft:overworld 4 5 6";
        var library = library();
        library.inbox(other, 4).store(fax("two", "brought"));
        var brought = library.export(other);
        library.inbox(block, 4).store(fax("one", "hello"));
        shelf.broken = true;
        library.setAside(block);
        // Room again, and a machine with faxes of its own is put back here before the next retry.
        shelf.broken = false;
        assertTrue(library.restore(block, brought));
        var again = library();
        assertTrue(again.keys().stream().anyMatch(each -> again.find(each).stored("201@a.craft", "one") != null),
                "the faxes set aside were written over");

        // A file which this version cannot use stays, and what was to go there is kept beside it.
        var name = FaxLibrary.name(block);
        shelf.files.get(name).putInt("format", 99);
        var later = library();
        later.restore(block, brought);
        assertEquals(99, shelf.files.get(name).getInt("format"));
        var last = library();
        assertTrue(last.keys().stream().anyMatch(each -> each.startsWith("kept " + block)
                && last.find(each).stored("201@a.craft", "two") != null), "the faxes which could not go back are lost");
    }

    @Test
    void oneBookChangesOneFile() {
        var library = library();
        library.inbox(key, 4).store(fax("one", "hello"));
        var second = FaxLibrary.key(new UUID(3, 4));
        library.inbox(second, 4).store(fax("two", "hello"));
        assertEquals(2, shelf.files.size());
        int before = shelf.writes;
        library.changed(key);
        shelf.flush();
        assertEquals(before + 1, shelf.writes);
    }

    @Test
    void lowDiskAndAFullWorldRefuseNewFaxes() {
        var inbox = library().inbox(key, 4);
        shelf.room = false;
        assertEquals("storage_full", inbox.admit("201@a.craft", false));
        shelf.room = true;
        limits.worldTextKiB = 0;
        assertEquals("full", inbox.admit("201@a.craft", false));
    }

    @Test
    void arrivalsAreLimitedEachSecond() {
        var inbox = library().inbox(key, 8);
        for (int i = 0; i < limits.arrivalsPerSecondWorld; i++) assertNull(inbox.admit("201@a.craft", false));
        assertEquals("busy", inbox.admit("201@a.craft", false));
    }

    @Test
    void aFileWhichCannotBeUsedIsNeverOverwritten() {
        var library = library();
        library.inbox(key, 4).store(fax("one", "hello"));
        var name = shelf.names().getFirst();
        shelf.files.get(name).putInt("format", 99);
        var later = library();
        assertNull(later.find(key));
        assertEquals("review", assertThrows(NetException.class, () -> later.book(key, 4)).code);
        assertEquals(99, shelf.files.get(name).getInt("format"));
    }
}
