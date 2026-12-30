package dev.trunkline.core.device;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class VaultBookTest {
    private static final long DAY = 86_400_000L;
    private static final UUID ANN = new UUID(0, 1);
    private static final UUID BEN = new UUID(0, 2);

    private static VaultBook<String> book(int global, int perOwner) {
        return new VaultBook<>(new VaultBook.Limits(global, perOwner, 14 * DAY));
    }

    private static UUID place(VaultBook<String> book, String pos, UUID owner) {
        return book.identify(null, pos, "router", owner, e -> true).id();
    }

    private static boolean park(VaultBook<String> book, UUID id, String pos, UUID owner, boolean contents) {
        return book.park(id, pos, "router", owner, "home", contents, "state", 1000);
    }

    @Test
    void anItemClaimsItsRecordOnceAndOnlyWithTheRightGeneration() {
        var book = book(10, 10);
        var id = place(book, "a", ANN);
        int gen = book.pointerGen(id);
        assertNull(book.claim(id, gen, "b", "router", e -> true), "it is still live");
        assertTrue(park(book, id, "a", ANN, false));
        assertEquals(gen, book.pointerGen(id), "the same before and after the block is gone");
        assertNull(book.claim(id, gen - 1, "b", "router", e -> true), "a stale item");
        assertNull(book.claim(id, gen, "b", "switch", e -> true), "another kind of block");
        var kept = book.claim(id, gen, "b", "router", e -> true);
        assertNotNull(kept);
        assertEquals("state", kept.data());
        assertEquals(ANN, kept.owner(), "the owner stays the owner");
        assertNull(book.claim(id, gen, "c", "router", e -> true), "a creative copy of the item gets nothing");
        assertTrue(book.get(id).live());
        assertEquals("b", book.get(id).pos());
    }

    @Test
    void anUndonePlacementLeavesTheItemsGenerationAndData() {
        var book = book(10, 10);
        var id = place(book, "a", ANN);
        park(book, id, "a", ANN, true);
        int gen = book.pointerGen(id);
        assertFalse(book.unclaim(id, "a", "home", true, 2000), "nothing was claimed");
        assertNotNull(book.claim(id, gen, "b", "router", e -> true));
        assertFalse(book.unclaim(id, "c", "home", true, 2000), "another place");
        assertTrue(book.unclaim(id, "b", "home", true, 2000));
        var entry = book.get(id);
        assertEquals(gen, entry.gen());
        assertFalse(entry.live());
        assertEquals("b", entry.pos(), "what was repointed on placing points here now");
        assertEquals("state", entry.data());
        assertTrue(entry.contents());
        assertNotNull(book.claim(id, gen, "c", "router", e -> true));
    }

    @Test
    void theRecordOfABlockWithoutAnIdIsFoundByPlaceKindAndOwner() {
        var book = book(10, 10);
        var id = place(book, "a", ANN);
        park(book, id, "a", ANN, false);
        assertEquals(id, book.parkedAt("a", "router", ANN).id());
        assertNull(book.parkedAt("a", "router", BEN));
        assertNull(book.parkedAt("a", "router", null));
        assertNull(book.parkedAt("a", "switch", ANN));
        assertNull(book.parkedAt("b", "router", ANN));
        book.clear(id, false, 2000);
        assertNull(book.parkedAt("a", "router", ANN), "a cleared record is for an operator only");
    }

    @Test
    void aPlacementWhichWasTakenBackCanBeMadeAgain() {
        var book = book(10, 10);
        var id = place(book, "a", ANN);
        park(book, id, "a", ANN, true);
        int gen = book.pointerGen(id);
        assertNotNull(book.claim(id, gen, "b", "router", e -> true));
        var again = book.claim(id, gen, "c", "router", e -> false);
        assertNotNull(again, "no block holds it, so the item still does");
        assertEquals("state", again.data());
    }

    @Test
    void aBlockWinsOverARecordParkedFromItsOwnPlace() {
        var book = book(10, 10);
        var id = place(book, "a", ANN);
        park(book, id, "a", ANN, false);
        var again = book.identify(id, "a", "router", ANN, e -> true);
        assertEquals(id, again.id());
        assertFalse(again.copy());
        assertTrue(book.get(id).live(), "left by a crash");
    }

    @Test
    void aCopyElsewhereGetsAnIdOfItsOwn() {
        var book = book(10, 10);
        var id = place(book, "a", ANN);
        var clone = book.identify(id, "b", "router", ANN, e -> true);
        assertTrue(clone.copy());
        assertNotEquals(id, clone.id());
        assertEquals("a", book.get(id).pos());

        park(book, id, "a", ANN, false);
        var late = book.identify(id, "c", "router", ANN, e -> true);
        assertTrue(late.copy(), "parked from somewhere else");
        assertFalse(book.get(id).live());
    }

    @Test
    void aDeviceMovedWithoutUsKeepsItsId() {
        var book = book(10, 10);
        var id = place(book, "a", ANN);
        var moved = book.identify(id, "b", "router", ANN, e -> false);
        assertEquals(id, moved.id());
        assertEquals("b", book.get(id).pos());
    }

    @Test
    void anUnknownIdIsTakenOn() {
        var book = book(10, 10);
        var id = UUID.randomUUID();
        var found = book.identify(id, "a", "router", ANN, e -> true);
        assertEquals(id, found.id());
        assertFalse(found.copy());
    }

    @Test
    void parkingIsRefusedOnlyWhenNothingMayGo() {
        var book = book(10, 2);
        var first = place(book, "a", ANN);
        var second = place(book, "b", ANN);
        var third = place(book, "c", ANN);
        assertTrue(park(book, first, "a", ANN, false));
        assertTrue(park(book, second, "b", ANN, false));
        assertFalse(book.canPark(ANN));
        assertFalse(park(book, third, "c", ANN, false), "nothing parked is cleared");
        assertTrue(book.get(third).live());
        assertTrue(book.canPark(BEN));

        book.clear(first, false, 2000);
        assertTrue(book.canPark(ANN));
        assertNotNull(book.get(first), "asking removes nothing");
        assertTrue(park(book, third, "c", ANN, false));
        assertNull(book.get(first), "the oldest cleared one went");
        assertEquals(first, book.drainErased().get(0).id());
    }

    @Test
    void recordsWithThingsInThemAreNeverDropped() {
        var book = book(1, 1);
        var first = place(book, "a", ANN);
        park(book, first, "a", ANN, true);
        book.clear(first, true, 2000);
        book.expire(100 * DAY);
        assertNotNull(book.get(first));
        assertFalse(book.canPark(BEN));
        book.emptied(first, "empty");
        book.expire(100 * DAY);
        assertNull(book.get(first));
    }

    @Test
    void clearedByItsOwnerItGoesAtOnceAndByAnotherAfterTheDays() {
        var book = book(10, 10);
        var mine = place(book, "a", ANN);
        park(book, mine, "a", ANN, false);
        assertTrue(book.clear(mine, true, 2000));
        assertNull(book.get(mine));

        var stolen = place(book, "b", ANN);
        park(book, stolen, "b", ANN, false);
        int gen = book.pointerGen(stolen);
        book.clear(stolen, false, 2000);
        assertNull(book.claim(stolen, gen, "c", "router", e -> true), "the thief's item is void");
        assertNull(book.claim(stolen, gen + 1, "c", "router", e -> true), "and a cleared record is not claimed");
        book.expire(2000 + 14 * DAY - 1);
        var again = book.give(stolen, 3000);
        assertNotNull(again);
        assertNull(book.claim(stolen, gen, "c", "router", e -> true), "older items stay void");
        assertNotNull(book.claim(stolen, again.gen(), "c", "router", e -> true));

        var other = place(book, "d", ANN);
        park(book, other, "d", ANN, false);
        book.clear(other, false, 2000);
        book.expire(2000 + 14 * DAY);
        assertNull(book.get(other));
    }

    @Test
    void anArchiveIsAClearedRecordOfItsOwn() {
        var book = book(10, 10);
        var id = book.archive(ANN, "a", "router", "home", "state", 1000);
        assertTrue(book.get(id).cleared());
        assertEquals(1, book.parked(ANN).size());
        assertNotNull(book.give(id, 2000));
    }

    @Test
    void aForgottenDeviceLeavesNothing() {
        var book = book(10, 10);
        var id = place(book, "a", ANN);
        book.forget(id);
        assertNull(book.get(id));
    }

    @Test
    void aMovedDeviceIsLiveAgainAndAClonedOneIsNot() {
        var book = book(10, 10);
        var id = place(book, "a", ANN);
        assertNull(book.moved(id, "b", "router", ANN), "a live one was copied, not moved");
        park(book, id, "a", ANN, true);
        assertNull(book.moved(id, "b", "switch", ANN));
        assertNull(book.moved(id, "b", "router", BEN));
        assertEquals("state", book.moved(id, "b", "router", ANN).data());
        assertTrue(book.get(id).live());
        assertEquals("b", book.get(id).pos());
        assertNull(book.get(id).data(), "the block has everything now");
        assertNull(book.give(id, 2000));
        assertNull(book.claim(id, book.get(id).gen(), "c", "router", e -> false), "no old item claims it");
    }

    @Test
    void aStrippedRecordHoldsNoThings() {
        var book = book(10, 10);
        var id = place(book, "a", ANN);
        assertFalse(book.strip(id, "bare"), "nothing kept yet");
        park(book, id, "a", ANN, true);
        assertTrue(book.strip(id, "bare"));
        assertEquals("bare", book.get(id).data());
        assertFalse(book.get(id).contents());
        book.claim(id, book.get(id).gen(), "b", "router", e -> true);
        assertTrue(book.strip(id, "claimed"));
        book.lost(id, "nothing", false, 3000);
        assertEquals("claimed", book.give(id, 4000).data());
    }
}
