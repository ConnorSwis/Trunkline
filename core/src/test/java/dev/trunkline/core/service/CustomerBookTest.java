package dev.trunkline.core.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.core.service.CustomerBook.Kind;
import dev.trunkline.core.service.CustomerBook.Options;
import dev.trunkline.core.service.CustomerBook.State;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;

/** The money rules, on the book by itself. */
class CustomerBookTest {
    private static final long NOON = 1_700_000_000_000L;
    private static final DeviceId ROUTER = new DeviceId(1);
    private static final DeviceId HOUSE = new DeviceId(2);
    private static final DeviceId OTHER = new DeviceId(3);

    private final CustomerBook book = new CustomerBook();

    private static void expectCode(String code, org.junit.jupiter.api.function.Executable action) {
        assertEquals(code, assertThrows(NetException.class, action).code);
    }

    private static Options request(String id) {
        return new Options(id, -1);
    }

    private CustomerBook.Result change(Change change, Options options, long now) {
        return book.apply(ROUTER, HOUSE, change, options, now);
    }

    @Test
    void theFirstServiceFieldGivesServiceAndWhatWasNotNamedIsWithoutLimit() {
        change(new Change().name("Till").address(Ip4.parse("10.0.0.9")), Options.NONE, NOON);
        assertFalse(book.record(ROUTER, HOUSE).service(), "a name and a reservation alone change nothing");
        var record = change(new Change().down(5000), Options.NONE, NOON).record();
        assertTrue(record.service());
        assertEquals(5000, record.down());
        assertEquals(0, record.up());
        assertEquals(-1, record.bytes());
        assertEquals(0, record.ends());
        assertEquals(EnumSet.allOf(Kind.class), record.allow());
        assertEquals("Till", record.name());
        // Only named fields change.
        record = change(new Change().up(2000), Options.NONE, NOON).record();
        assertEquals(5000, record.down());
        record = change(new Change().noService(), Options.NONE, NOON).record();
        assertFalse(record.service());
        assertEquals("Till", record.name());
        assertEquals(Ip4.parse("10.0.0.9"), record.address());
    }

    @Test
    void addingCountsFromNowOrTheEndAndFromWhatIsLeft() {
        var record = change(new Change().addSeconds(60).addBytes(1000), request("a"), NOON).record();
        assertEquals(NOON + 60_000, record.ends());
        assertEquals(1000, record.bytes());
        record = change(new Change().addSeconds(60).addBytes(1000), request("b"), NOON + 1000).record();
        assertEquals(NOON + 120_000, record.ends(), "from the end which is later than now");
        assertEquals(2000, record.bytes());
        record = change(new Change().addSeconds(60), request("c"), NOON + 500_000).record();
        assertEquals(NOON + 560_000, record.ends(), "from now, the end is past");
        change(new Change().bytes(-1).ends(0), Options.NONE, NOON);
        record = change(new Change().addBytes(5).addSeconds(5), request("d"), NOON).record();
        assertEquals(5, record.bytes(), "adding to no limit sets one");
        assertEquals(NOON + 5000, record.ends());
    }

    @Test
    void addingNeedsARequestId() {
        expectCode("invalid", () -> change(new Change().addBytes(1), Options.NONE, NOON));
        expectCode("invalid", () -> change(new Change().addSeconds(1), Options.NONE, NOON));
        expectCode("invalid", () -> change(new Change().addBytes(1), request("two words"), NOON));
        expectCode("invalid", () -> change(new Change().addBytes(1), request("x".repeat(65)), NOON));
        assertNull(book.record(ROUTER, HOUSE));
    }

    @Test
    void theSameRequestTwiceAnswersTheFirstResultAndDoesNothing() {
        var first = change(new Change().addBytes(1000), request("order-1"), NOON);
        assertFalse(first.repeated());
        change(new Change().addBytes(50), request("order-2"), NOON);
        var again = change(new Change().addBytes(1000), request("order-1"), NOON + 5000);
        assertTrue(again.repeated());
        assertEquals(first.record(), again.record(), "the first answer, not the state of now");
        assertEquals(1050, book.record(ROUTER, HOUSE).bytes());
        assertEquals("order-1", book.receipt(ROUTER, "order-1").requestId());
        assertNull(book.receipt(ROUTER, "order-9"));
    }

    @Test
    void theSameRequestIdForAnythingElseIsAConflict() {
        change(new Change().addBytes(1000), request("order-1"), NOON);
        expectCode("conflict", () -> change(new Change().addBytes(2000), request("order-1"), NOON));
        expectCode("conflict", () -> book.apply(ROUTER, OTHER, new Change().addBytes(1000), request("order-1"), NOON));
        assertEquals(1000, book.record(ROUTER, HOUSE).bytes());
        assertNull(book.record(ROUTER, OTHER));
    }

    @Test
    void aStaleRevisionChangesNothingButARetryOfADoneRequestStillAnswers() {
        var record = change(new Change().down(5000), Options.NONE, NOON).record();
        change(new Change().down(6000), new Options(null, record.revision()), NOON);
        expectCode("stale_revision", () -> change(new Change().down(7000), new Options(null, record.revision()), NOON));
        expectCode("stale_revision", () -> book.apply(ROUTER, OTHER, new Change().down(7000),
                new Options(null, 5), NOON));
        assertEquals(6000, book.record(ROUTER, HOUSE).down());
        var options = new Options("renew", book.record(ROUTER, HOUSE).revision());
        change(new Change().addBytes(10), options, NOON);
        assertTrue(change(new Change().addBytes(10), options, NOON).repeated());
        assertEquals(10, book.record(ROUTER, HOUSE).bytes());
    }

    @Test
    void aChangeIsAllOrNothing() {
        change(new Change().name("Till").down(5000).bytes(100), Options.NONE, NOON);
        var before = book.record(ROUTER, HOUSE);
        expectCode("invalid", () -> change(new Change().name("Shop").up(2000).down(5), request("r"), NOON));
        expectCode("invalid", () -> change(new Change().name("Shop").addBytes(CustomerBook.MAX_BYTES), request("s"), NOON));
        expectCode("invalid", () -> change(new Change().noService().down(5000), Options.NONE, NOON));
        expectCode("invalid", () -> change(new Change().name("x".repeat(33)).down(5000), Options.NONE, NOON));
        assertEquals(before, book.record(ROUTER, HOUSE));
        assertNull(book.receipt(ROUTER, "r"), "a refused request may be sent again, corrected");
        assertEquals(5100, change(new Change().addBytes(5000), request("r"), NOON).record().bytes());
    }

    @Test
    void aFullReceiptTableRefusesAndNeverDropsAYoungReceipt() {
        for (int i = 0; i < CustomerBook.MAX_RECEIPTS; i++) change(new Change().addBytes(1), request("r" + i), NOON);
        expectCode("limit", () -> change(new Change().addBytes(1), request("more"),
                NOON + CustomerBook.KEEP_MILLIS - 1));
        assertEquals(CustomerBook.MAX_RECEIPTS, book.record(ROUTER, HOUSE).bytes(), "refused and not applied");
        assertTrue(change(new Change().addBytes(1), request("r0"), NOON + 1).repeated(), "a retry needs no room");
        // A change without a request id needs no receipt.
        change(new Change().down(5000), Options.NONE, NOON);
        change(new Change().addBytes(1), request("more"), NOON + CustomerBook.KEEP_MILLIS);
        assertNull(book.receipt(ROUTER, "r0"), "a day old, so it made room");
    }

    @Test
    void recordsUseAndReceiptsSurviveARestartAndTravelWithTheRouter() {
        change(new Change().name("Till").blocked(true).down(5000).allow(EnumSet.of(Kind.DATA)).addBytes(1000)
                .addSeconds(60), request("order"), NOON);
        book.charge(ROUTER, HOUSE, false, Kind.DATA, false, 40, NOON);
        book.charge(ROUTER, OTHER, true, Kind.DATA, false, 7, NOON);
        var record = book.record(ROUTER, HOUSE);

        var restarted = new CustomerBook();
        restarted.load(book.save());
        assertEquals(record, restarted.record(ROUTER, HOUSE));
        assertEquals(960, record.bytes());
        assertEquals(40, record.usedUp());
        assertTrue(restarted.apply(ROUTER, HOUSE, new Change().name("Till").blocked(true).down(5000)
                .allow(EnumSet.of(Kind.DATA)).addBytes(1000).addSeconds(60), request("order"), NOON).repeated());

        var moved = new CustomerBook();
        var there = new DeviceId(9);
        moved.load(there, book.save(ROUTER));
        assertEquals(record, moved.record(there, HOUSE));
        assertEquals(7, moved.record(there, OTHER).usedDown());
        assertEquals("order", moved.receipt(there, "order").requestId());
        // Revisions go on, so that an edit of a record read before the move is not mistaken for a new one.
        assertTrue(moved.apply(there, HOUSE, new Change().down(6000), Options.NONE, NOON).record().revision()
                > record.revision());
    }

    @Test
    void theStateIsTheFirstThatHolds() {
        assertEquals(State.OPEN, book.status(ROUTER, HOUSE, false, false, true, NOON));
        assertEquals(State.CLOSED, book.status(ROUTER, HOUSE, false, false, false, NOON));
        change(new Change().bytes(0).ends(NOON + 10), Options.NONE, NOON);
        assertEquals(State.USED_UP, book.status(ROUTER, HOUSE, false, false, true, NOON));
        assertEquals(State.ENDED, book.status(ROUTER, HOUSE, false, false, true, NOON + 10));
        assertEquals(State.WAITING, book.status(ROUTER, HOUSE, false, true, true, NOON + 10));
        assertEquals(State.BLOCKED, book.status(ROUTER, HOUSE, true, true, true, NOON + 10));
        change(new Change().bytes(-1).ends(0), Options.NONE, NOON);
        assertEquals(State.ACTIVE, book.status(ROUTER, HOUSE, false, false, false, NOON));
        assertEquals("used_up", State.USED_UP.word());
    }

    @Test
    void admittingFollowsServiceKindsAndSpeedAndChargingOnlyTakesWhatIsNotFree() {
        assertEquals(0, book.admit(ROUTER, HOUSE, false, Kind.DATA, false, true, 100, NOON, 0));
        assertEquals(CustomerBook.RESTRICTED, book.admit(ROUTER, HOUSE, false, Kind.DATA, false, false, 100, NOON, 0));
        assertEquals(0, book.admit(ROUTER, HOUSE, false, Kind.DATA, true, false, 100, NOON, 0));
        change(new Change().allow(EnumSet.of(Kind.VOICE)).bytes(100), Options.NONE, NOON);
        assertEquals(CustomerBook.RESTRICTED, book.admit(ROUTER, HOUSE, false, Kind.DATA, false, true, 10, NOON, 0));
        assertEquals(0, book.admit(ROUTER, HOUSE, false, Kind.VOICE, false, false, 10, NOON, 0));
        assertFalse(book.charge(ROUTER, HOUSE, false, Kind.VOICE, true, 60, NOON));
        assertEquals(100, book.record(ROUTER, HOUSE).bytes());
        assertTrue(book.charge(ROUTER, HOUSE, false, Kind.VOICE, false, 150, NOON), "ran out with this packet");
        assertEquals(CustomerBook.RESTRICTED, book.admit(ROUTER, HOUSE, false, Kind.VOICE, false, true, 10, NOON, 0));
        assertEquals(210, book.record(ROUTER, HOUSE).usedUp());

        // A burst of 65,536 bytes passes at once; the rest waits, and too long a wait is refused.
        change(new Change().bytes(-1).allow(EnumSet.allOf(Kind.class)).down(10_000), Options.NONE, NOON);
        assertEquals(0, book.admit(ROUTER, HOUSE, true, Kind.DATA, false, true, 65_536, NOON, 0));
        book.charge(ROUTER, HOUSE, true, Kind.DATA, false, 65_536, NOON);
        assertEquals(500_000, book.admit(ROUTER, HOUSE, true, Kind.DATA, false, true, 5_000, NOON, 0));
        assertEquals(CustomerBook.RATE_LIMITED,
                book.admit(ROUTER, HOUSE, true, Kind.DATA, false, true, 40_000, NOON, 0));
        assertEquals(0, book.admit(ROUTER, HOUSE, false, Kind.DATA, false, true, 40_000, NOON, 0), "each direction");
        assertEquals(0, book.admit(ROUTER, HOUSE, true, Kind.DATA, false, true, 5_000, NOON, 20), "a second later");
    }

    @Test
    void theEndOfAServiceIsToldOnceWhenItsTimeComes() {
        change(new Change().ends(NOON + 1000), Options.NONE, NOON);
        change(new Change().ends(NOON + 2000), Options.NONE, NOON);
        assertTrue(book.ended(NOON + 1000).isEmpty(), "the old end was replaced");
        assertEquals(NOON + 2000, book.nextDeadline());
        assertEquals(HOUSE, book.ended(NOON + 2000).getFirst().device());
        assertTrue(book.ended(NOON + 9000).isEmpty());
    }

    @Test
    void theTablesAreBounded() {
        for (int i = 0; i < CustomerBook.MAX_RECORDS; i++) {
            book.apply(ROUTER, new DeviceId(1000 + i), new Change().bytes(i == 3 ? 0 : -1), Options.NONE, NOON);
        }
        book.apply(ROUTER, new DeviceId(5), new Change().down(5000), Options.NONE, NOON);
        assertEquals(CustomerBook.MAX_RECORDS, book.records(ROUTER).size(), "the used up one made room");
        assertNull(book.record(ROUTER, new DeviceId(1003)));
        expectCode("limit", () -> book.apply(ROUTER, new DeviceId(6), new Change().down(5000), Options.NONE, NOON));

        for (int i = 0; i < CustomerBook.MAX_USAGE; i++) {
            book.charge(OTHER, new DeviceId(i), false, Kind.DATA, false, 1, i);
        }
        book.charge(OTHER, new DeviceId(0), false, Kind.DATA, false, 1, 5000);
        book.charge(OTHER, new DeviceId(9999), false, Kind.DATA, false, 1, 5001);
        assertNull(book.record(OTHER, new DeviceId(1)), "the longest idle row went");
        assertEquals(2, book.record(OTHER, new DeviceId(0)).usedUp(), "busy again, so kept");

        // Every record may carry a name and a block.
        for (int i = 0; i < CustomerBook.MAX_RECORDS; i++) {
            book.apply(HOUSE, new DeviceId(100 + i), new Change().name("n" + i).blocked(true), Options.NONE, NOON);
        }
        assertEquals(CustomerBook.MAX_RECORDS, book.blocked(HOUSE).size());
        expectCode("limit", () -> book.apply(HOUSE, OTHER, new Change().blocked(true), Options.NONE, NOON));

        var third = new DeviceId(7);
        for (int i = 0; i < CustomerBook.MAX_RESERVATIONS; i++) {
            book.apply(third, new DeviceId(100 + i), new Change().address(new Ip4(0x0A000000 + i)), Options.NONE, NOON);
        }
        expectCode("limit", () -> book.apply(third, OTHER, new Change().address(Ip4.parse("10.9.9.9")),
                Options.NONE, NOON));
        assertEquals(new DeviceId(105), book.reservedFor(third, new Ip4(0x0A000005)));
    }

    @Test
    void theKeptCountsMatchAWalkAfterRandomChanges() {
        var random = new java.util.Random(11);
        for (int i = 0; i < 20_000; i++) {
            var device = new DeviceId(1 + random.nextInt(1500));
            var change = new Change();
            switch (random.nextInt(10)) {
                case 0 -> change.name(random.nextBoolean() ? "" : "n" + i);
                case 1 -> change.blocked(random.nextBoolean());
                case 2 -> change.address(random.nextBoolean() ? null : new Ip4(0x0A000000 + random.nextInt(600)));
                case 3 -> change.noService();
                case 4 -> change.down(5000);
                case 5 -> change.bytes(random.nextInt(2) * 100);
                case 6 -> {
                    book.forget(ROUTER, device);
                    continue;
                }
                case 7 -> {
                    book.charge(ROUTER, device, false, Kind.DATA, false, 60, NOON + i);
                    continue;
                }
                case 8 -> {
                    book.unblock(ROUTER, device);
                    continue;
                }
                default -> {
                    book.owner(ROUTER, device, "player" + random.nextInt(5));
                    continue;
                }
            }
            try {
                book.apply(ROUTER, device, change, Options.NONE, NOON);
            } catch (NetException refused) {
                assertTrue(refused.code.equals("limit") || refused.code.equals("exists"), refused.code);
            }
            if (i % 500 == 0) assertTrue(book.consistent(ROUTER), "after change " + i);
        }
        assertTrue(book.consistent(ROUTER));
        var moved = new CustomerBook();
        moved.load(ROUTER, book.save(ROUTER));
        assertTrue(moved.consistent(ROUTER));
        assertEquals(book.blocked(ROUTER), moved.blocked(ROUTER));
        assertEquals(book.addresses(ROUTER), moved.addresses(ROUTER));
    }

    @Test
    void forgettingRemovesTheRecordAndNonsenseIsRefused() {
        change(new Change().name("Till").down(5000), Options.NONE, NOON);
        assertTrue(book.forget(ROUTER, HOUSE));
        assertFalse(book.forget(ROUTER, HOUSE));
        assertNull(book.record(ROUTER, HOUSE));
        expectCode("invalid", () -> change(new Change().down(5), Options.NONE, NOON));
        expectCode("invalid", () -> change(new Change().bytes(-2), Options.NONE, NOON));
        expectCode("invalid", () -> change(new Change().ends(-1), Options.NONE, NOON));
        expectCode("invalid", () -> change(new Change().addBytes(-1), request("n"), NOON));
    }
}
