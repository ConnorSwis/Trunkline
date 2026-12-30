package dev.trunkline.core.locker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.json.Json;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class LockerTest {
    private static String code(LockerException e) {
        return e.code;
    }

    @Test
    void codesAreFourDigitsAndDifferWithinALocker() {
        var book = new LockerBook();
        var random = new Random(1);
        assertEquals("0042", book.setCode(0, "0042", random));
        assertEquals("taken", code(assertThrows(LockerException.class, () -> book.setCode(1, "0042", random))));
        assertEquals("0042", book.setCode(0, "0042", random), "its own code again");
        for (var bad : List.of("42", "12345", "12a4", "")) {
            assertEquals("invalid", code(assertThrows(LockerException.class, () -> book.setCode(1, bad, random))));
        }
        assertThrows(LockerException.class, () -> book.setCode(6, "1111", random));
        var seen = new HashSet<String>();
        for (int slot = 0; slot < LockerBook.SLOTS; slot++) {
            var given = book.setCode(slot, null, random);
            assertTrue(LockerBook.validCode(given), given);
            assertTrue(seen.add(given), "doubled " + given);
            assertEquals(slot, book.find(given));
        }
        assertEquals(-1, book.find("abcd"));
    }

    @Test
    void anEmptiedSlotIsFreedUnlessItsCodeIsKept() {
        var book = new LockerBook();
        book.setCode(2, "1234", new Random(1));
        assertFalse(book.closed(2, false, false), "a code set ahead stays when tried on an empty slot");
        assertFalse(book.closed(2, true, true), "something is left");
        assertTrue(book.closed(2, true, false));
        assertFalse(book.used(2));
        assertEquals(-1, book.find("1234"));

        book.setCode(2, "1234", new Random(1));
        book.keep(2, true);
        assertFalse(book.closed(2, true, false));
        assertEquals(2, book.find("1234"));
        assertEquals("not_empty", code(assertThrows(LockerException.class, () -> book.clear(2, false))));
        book.clear(2, true);
        assertFalse(book.used(2));
        assertFalse(book.keep(2));
        assertEquals("free", code(assertThrows(LockerException.class, () -> book.keep(2, true))));
    }

    @Test
    void fiveWrongCodesInAMinuteLockForAMinute() {
        var keypad = new Keypad();
        for (int i = 0; i < 4; i++) assertFalse(keypad.wrong(i));
        assertFalse(keypad.locked(5));
        assertTrue(keypad.wrong(1199));
        assertTrue(keypad.locked(1199 + Keypad.LOCKED - 1));
        assertFalse(keypad.locked(1199 + Keypad.LOCKED));

        var slow = new Keypad();
        for (int i = 0; i < 20; i++) assertFalse(slow.wrong(i * 301L), "five within a minute never happen");
    }

    @Test
    void savedSlotsComeBackAndOldDataGetsFreshCodes() {
        var random = new Random(7);
        var book = new LockerBook();
        book.restore(0, "1111", true);
        book.restore(1, "1111", false); // doubled
        book.restore(2, "nope", false);
        book.restore(9, "2222", false);
        assertTrue(book.keep(0));
        assertFalse(book.used(1));
        assertFalse(book.used(2));

        // A locker of 0.2 has things in slots and none of the new codes.
        assertTrue(book.adopt(new boolean[] { true, true, false, true, false, false }, random));
        assertEquals("1111", book.code(0));
        assertTrue(book.used(1) && book.used(3));
        assertFalse(book.used(2));
        assertNotEquals(book.code(1), book.code(3));
        assertFalse(book.adopt(new boolean[] { true, true, false, true, false, false }, random));
        book.reset();
        assertFalse(book.anyUsed());
    }

    @Test
    void keysAreMadeFreshAndProveOnlyWhatTheySigned() {
        var key = LockerKey.generate();
        assertEquals(LockerKey.LENGTH, key.length());
        assertNotEquals(key, LockerKey.generate());
        var proof = LockerKey.proof(key, "call", "aa", "{}");
        assertTrue(LockerKey.proves(key, "call", "aa", "{}", proof));
        assertFalse(LockerKey.proves(key, "reply", "aa", "{}", proof));
        assertFalse(LockerKey.proves(key, "call", "ab", "{}", proof));
        assertFalse(LockerKey.proves(key, "call", "aa", "{ }", proof));
        assertFalse(LockerKey.proves(LockerKey.generate(), "call", "aa", "{}", proof));
        assertFalse(LockerKey.proves("", "call", "aa", "{}", LockerKey.proof("", "call", "aa", "{}")));
    }

    @Test
    void aCallRunsOnceAndAReplayIsNotDoneAgain() {
        var guard = new LockerGuard();
        var key = LockerKey.generate();
        var nonce = guard.hello("a", 0);
        var proof = LockerKey.proof(key, "call", nonce, "{}");
        assertEquals(LockerGuard.Verdict.REFUSE, guard.call("b", key, nonce, "{}", proof, 1).verdict(),
                "another source");
        assertEquals(LockerGuard.Verdict.RUN, guard.call("a", key, nonce, "{}", proof, 1).verdict());
        assertEquals(LockerGuard.Verdict.SILENT, guard.call("a", key, nonce, "{}", proof, 2).verdict());
        guard.answered(nonce, "done");
        var again = guard.call("a", key, nonce, "{}", proof, 3);
        assertEquals(LockerGuard.Verdict.AGAIN, again.verdict());
        assertEquals("done", again.reply());
        assertEquals(LockerGuard.Verdict.REFUSE,
                guard.call("a", key, nonce, "{}", proof, LockerGuard.NONCE_TICKS).verdict(), "expired");
        assertEquals(LockerGuard.Verdict.REFUSE, guard.call("a", key, "made-up", "{}", proof, 4).verdict());
    }

    @Test
    void guessersAndFloodsGetSilence() {
        var guard = new LockerGuard();
        var key = LockerKey.generate();
        for (int i = 0; i < LockerGuard.BAD_PROOFS; i++) {
            var nonce = guard.hello("guesser", i);
            assertNotNull(nonce);
            assertEquals(LockerGuard.Verdict.REFUSE,
                    guard.call("guesser", key, nonce, "{}", "00", i).verdict());
        }
        assertNull(guard.hello("guesser", 10));
        assertEquals(LockerGuard.Verdict.SILENT, guard.call("guesser", key, "x", "{}", "00", 10).verdict());
        assertNotNull(guard.hello("guesser", 10 + LockerGuard.BAD_WINDOW));
        for (int i = 0; i < LockerGuard.HELLOS; i++) assertNotNull(guard.hello("eager", 0));
        assertNull(guard.hello("eager", 1));
        assertNotNull(guard.hello("eager", LockerGuard.HELLO_WINDOW));
    }

    private static final class Shelf implements LockerCommands.Target {
        final LockerBook book = new LockerBook();
        final List<List<Map<String, Object>>> things = new ArrayList<>();
        int saved;

        Shelf() {
            for (int i = 0; i < LockerBook.SLOTS; i++) things.add(new ArrayList<>());
        }

        @Override
        public LockerBook book() {
            return book;
        }

        @Override
        public List<Map<String, Object>> items(int slot) {
            return things.get(slot);
        }

        int open = -1;

        @Override
        public boolean busy(int slot) {
            return slot == open;
        }

        @Override
        public void changed() {
            saved++;
        }

        Map<?, ?> run(String body) {
            return (Map<?, ?>) Json.parse(LockerCommands.run(this, body, new Random(3)), 100_000);
        }
    }

    @Test
    void commandsSetAndClearCodesButMoveNothing() {
        var shelf = new Shelf();
        assertEquals("5678", shelf.run("{\"op\":\"setCode\",\"slot\":1,\"code\":\"5678\"}").get("result"));
        assertEquals(1L, shelf.run("{\"op\":\"find\",\"code\":\"5678\"}").get("result"));
        assertEquals("taken", shelf.run("{\"op\":\"setCode\",\"slot\":2,\"code\":\"5678\"}").get("code"));
        assertEquals("invalid", shelf.run("{\"op\":\"setCode\",\"slot\":2,\"code\":5678}").get("code"));
        assertEquals("invalid", shelf.run("{\"op\":\"setCode\",\"slot\":7}").get("code"));
        assertEquals("invalid", shelf.run("{\"op\":\"load\",\"slot\":1}").get("code"));
        assertEquals("invalid", shelf.run("nonsense").get("code"));
        shelf.things.get(0).add(Map.of("name", "minecraft:apple", "count", 3));
        assertEquals("not_empty", shelf.run("{\"op\":\"clearCode\",\"slot\":1}").get("code"));
        assertEquals(true, shelf.run("{\"op\":\"keepCode\",\"slot\":1,\"on\":true}").get("result"));
        var slots = (List<?>) shelf.run("{\"op\":\"slots\"}").get("result");
        assertEquals(LockerBook.SLOTS, slots.size());
        // A code is said once, when it is made; the list does not repeat it.
        assertFalse(((Map<?, ?>) slots.get(0)).containsKey("code"));
        assertEquals(2, shelf.saved);
    }

    @Test
    void aSlotSomebodyHasOpenIsNotFreed() {
        var shelf = new Shelf();
        shelf.run("{\"op\":\"setCode\",\"slot\":1,\"code\":\"5678\"}");
        shelf.open = 0;
        assertEquals("busy", shelf.run("{\"op\":\"clearCode\",\"slot\":1}").get("code"));
        assertTrue(shelf.book.used(0));
        shelf.open = -1;
        assertEquals(true, shelf.run("{\"op\":\"clearCode\",\"slot\":1}").get("result"));
    }

    @Test
    void oneCallersNoncesDoNotPushOutAnothers() {
        var guard = new LockerGuard();
        var key = LockerKey.generate();
        var mine = guard.hello("owner", 0);
        for (int source = 0; source < 3; source++) {
            for (int i = 0; i < LockerGuard.HELLOS; i++) guard.hello("hostile-" + source, 1);
        }
        assertEquals(LockerGuard.Verdict.RUN,
                guard.call("owner", key, mine, "{}", LockerKey.proof(key, "call", mine, "{}"), 2).verdict());
    }

    @Test
    void aFullLockerStillFitsOneDatagram() {
        var shelf = new Shelf();
        for (var things : shelf.things) {
            for (int i = 0; i < 9; i++) {
                things.add(Map.of("name", "somemod:" + "a_thing_with_a_very_long_registry_name_".repeat(3) + i, "count", 64));
            }
        }
        var reply = LockerCommands.run(shelf, "{\"op\":\"slots\"}", new Random(3));
        assertTrue(reply.length() < 7000, "length " + reply.length());
        assertTrue(reply.contains("\"more\":6"), reply);
    }
}
