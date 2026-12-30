package dev.trunkline.mod.cell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.mod.cell.NetworkChooser.Candidate;
import dev.trunkline.mod.cell.NetworkChooser.Id;
import java.util.List;
import org.junit.jupiter.api.Test;

class NetworkChooserTest {
    private static final Id HOME = new Id("Home", "ap", "ann");
    private static final Id SHOP = new Id("Shop", "ap", "ann");
    private static final Id MAST = new Id("Mast", "tower", "ann");
    private static final Id CAFE = new Id("Cafe", "ap", "bea");
    private static final Id HILL = new Id("Hill", "tower", "bea");

    private final NetworkChooser chooser = new NetworkChooser();

    private static Candidate known(Id id, int signal) {
        return new Candidate(id, id.wifi() ? 0 : 1, true, true, signal);
    }

    private static Candidate open(Id id, int signal) {
        return new Candidate(id, id.wifi() ? 2 : 3, true, true, signal);
    }

    private Id step(long now, Candidate... around) {
        return chooser.step(now, List.of(around), true, false);
    }

    @Test
    void knownWifiThenKnownTowerThenOpenOnesAndTheStrongestWithinAGroup() {
        assertEquals(HOME, step(0, open(CAFE, 4), known(MAST, 4), known(HOME, 1)));
        chooser.skip(HOME);
        assertEquals(MAST, step(1, open(CAFE, 4), known(MAST, 4), known(HOME, 4)), "a forgotten one is passed over");
        assertEquals(CAFE, new NetworkChooser().step(0, List.of(open(HILL, 4), open(CAFE, 1)), true, false));
        assertEquals(SHOP, new NetworkChooser().step(0, List.of(known(HOME, 2), known(SHOP, 3)), true, false));
        assertNull(new NetworkChooser().step(0, List.of(new Candidate(CAFE, 2, true, false, 4),
                new Candidate(HOME, 0, false, true, 4)), true, false), "not to be joined unasked, or no key");
    }

    @Test
    void aWeakWifiWhichNeedsAPlanComesAfterATower() {
        var weak = known(HOME, 2).plan(true);
        assertEquals(MAST, step(0, weak, known(MAST, 4)));
        assertEquals(MAST, step(500, weak, known(MAST, 4)));
        // With a good signal it is preferred again, once that has held.
        assertEquals(MAST, step(501, known(HOME, 3).plan(true), known(MAST, 4)));
        assertEquals(HOME, step(601, known(HOME, 3).plan(true), known(MAST, 4)));
        assertEquals(MAST, step(602, weak, known(MAST, 4)));
        assertEquals(HOME, new NetworkChooser().step(0, List.of(weak), true, false), "better than nothing");
    }

    @Test
    void aStrongerNetworkOfTheSameKindDoesNotTakeOver() {
        assertEquals(HOME, step(0, known(HOME, 2)));
        assertEquals(HOME, step(500, known(HOME, 1), known(SHOP, 4)));
    }

    @Test
    void wifiTakesOverFromTheTowerOnlyAfterItHasHeld() {
        assertEquals(MAST, step(0, known(MAST, 4)));
        assertEquals(MAST, step(10, known(MAST, 4), known(HOME, 1)));
        assertEquals(MAST, step(500, known(MAST, 4), known(HOME, 1)), "one bar is not enough");
        assertEquals(MAST, step(510, known(MAST, 4), known(HOME, 2)));
        assertEquals(MAST, step(600, known(MAST, 4), known(HOME, 2)));
        assertEquals(MAST, step(605, known(MAST, 4), known(HOME, 1)), "it dropped: the five seconds start again");
        assertEquals(MAST, step(610, known(MAST, 4), known(HOME, 3)));
        assertEquals(MAST, step(709, known(MAST, 4), known(HOME, 3)));
        assertEquals(HOME, step(710, known(MAST, 4), known(HOME, 3)));
        assertEquals(HOME, step(720, known(MAST, 4), known(HOME, 1)), "kept while it is there at all");
        assertEquals(MAST, step(730, known(MAST, 4)), "lost: the tower at once");
    }

    @Test
    void wifiWithoutAnAddressIsLeftAndNotTriedForAMinute() {
        assertEquals(HOME, chooser.step(0, List.of(known(HOME, 4), known(MAST, 4)), false, false));
        assertEquals(HOME, chooser.step(199, List.of(known(HOME, 4), known(MAST, 4)), false, false));
        assertEquals(MAST, chooser.step(200, List.of(known(HOME, 4), known(MAST, 4)), false, false));
        assertEquals(MAST, step(1399, known(HOME, 4), known(MAST, 4)));
        assertEquals(HOME, step(1400, known(HOME, 4), known(MAST, 4)));
    }

    @Test
    void nothingChangesWhileSomethingRuns() {
        assertEquals(MAST, step(0, known(MAST, 4)));
        for (long now = 10; now <= 300; now += 10) {
            assertEquals(MAST, chooser.step(now, List.of(known(MAST, 4), known(HOME, 4)), true, true));
        }
        assertEquals(MAST, chooser.step(310, List.of(known(HOME, 4)), false, true), "not even when it is lost");
        assertEquals(HOME, step(320, known(HOME, 4)));
    }

    @Test
    void aChoiceByHandStaysUntilItIsLostOrGivenUp() {
        step(0, known(HOME, 4), known(MAST, 4));
        chooser.pick(MAST, 10);
        assertEquals(MAST, step(20, known(HOME, 4), known(MAST, 4)));
        assertEquals(MAST, step(900, known(HOME, 4), known(MAST, 4)));
        assertTrue(chooser.manual());
        chooser.automatic();
        assertEquals(HOME, step(910, known(HOME, 4), known(MAST, 4)));

        chooser.pick(CAFE, 920);
        assertEquals(CAFE, chooser.step(2000, List.of(known(HOME, 4), open(CAFE, 1)), false, false),
                "kept without an address too: the player asked for it");
        assertEquals(HOME, step(2010, known(HOME, 4)));
        assertFalse(chooser.manual(), "lost, so automatic again");
    }
}
