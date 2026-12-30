package dev.trunkline.mod.fax;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.fax.FaxDocument;
import java.util.List;
import org.junit.jupiter.api.Test;

class FaxBookTest {
    private static FaxDocument page(String text) {
        return new FaxDocument("T", List.of(text));
    }

    private static FaxBook.Received add(FaxBook book, String id) {
        return book.add(id, "201@a.craft", page("text " + id), 0, false);
    }

    @Test
    void aSendWhichWaitedWhenTheBookWasSavedHasFailed() {
        var book = new FaxBook(4);
        book.addSent(new FaxBook.Sent("s", "201", "T", 1, 0, "sending", "", "h", ""));
        assertEquals("interrupted", FaxBook.load(book.save()).sent().getFirst().state());
    }

    @Test
    void onlyAFinishedFaxMakesRoom() {
        var book = new FaxBook(2);
        var first = add(book, "one");
        add(book, "two");
        assertNull(add(book, "three"));
        assertEquals(2, book.received().size());
        book.markPrinted(first.seq());
        assertNotNull(add(book, "three"));
        assertNull(book.find(first.seq()));
    }

    @Test
    void aProgramHasToAcknowledgeBeforeAFaxMayGo() {
        var book = new FaxBook(1);
        book.programOwned(true);
        var first = add(book, "one");
        book.markPrinted(first.seq());
        assertNull(add(book, "two"), "printed but not read by the program");
        book.ack(first.seq());
        assertNotNull(add(book, "two"));
    }

    @Test
    void withoutAutomaticPrintingAnAcknowledgedFaxMayGoUnlessAskedToPrint() {
        var book = new FaxBook(1);
        book.programOwned(true);
        book.autoPrint(false);
        var first = add(book, "one");
        book.ack(first.seq());
        book.queue(first.seq());
        assertNull(add(book, "two"), "still to be printed");
        book.markPrinted(first.seq());
        assertNotNull(add(book, "two"));
    }

    @Test
    void theByteLimitRefusesAndRemovesNothing() {
        var book = new FaxBook(8);
        var first = book.add("a", "201", page("x".repeat(600)), 0, false, 1000);
        assertNull(book.add("b", "201", page("y".repeat(600)), 0, false, 1000));
        assertEquals(1, book.received().size());
        book.markPrinted(first.seq());
        assertNotNull(book.add("b", "201", page("y".repeat(600)), 0, false, 1000));
        assertEquals(600, book.size());
    }

    @Test
    void referencesAreBoundedAndSurviveASave() {
        var book = new FaxBook(4);
        for (int i = 0; i < FaxBook.MAX_REFS + 5; i++) book.addRef(new FaxBook.Ref("r" + i, "id" + i, "delivered"));
        var read = FaxBook.load(book.save());
        assertNull(read.ref("r4"));
        assertEquals("id5", read.ref("r5").id());
    }
}
