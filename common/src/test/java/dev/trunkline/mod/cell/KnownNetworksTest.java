package dev.trunkline.mod.cell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.persist.Tree;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class KnownNetworksTest {
    private static final NetworkChooser.Id HOME = new NetworkChooser.Id("Home", "ap", "ann");

    private static Function<String, String> keyIs(String right) {
        return key -> key.equals(right) ? "ok" : "wrong_key";
    }

    @Test
    void theSameNameOfAnotherOwnerGetsNeitherThePasswordNorTheChoice() {
        var known = new KnownNetworks();
        known.remember("Home", "ap", "ann", "secret");
        var mine = known.judge(HOME, true, 4, keyIs("secret"));
        assertEquals(0, mine.candidate().rank());
        assertTrue(mine.candidate().auto() && mine.candidate().usable());
        assertEquals("secret", mine.key());

        var other = new NetworkChooser.Id("Home", "ap", "mallory");
        var locked = known.judge(other, true, 4, keyIs("secret"));
        assertEquals("", locked.key());
        assertFalse(locked.candidate().usable());
        var open = known.judge(other, false, 4, keyIs(""));
        assertFalse(open.candidate().auto(), "not joined by itself, open or not");
        assertTrue(known.judge(new NetworkChooser.Id("Cafe", "ap", "bea"), false, 4, keyIs("")).candidate().auto());
        known.openNetworks(false);
        assertFalse(known.judge(new NetworkChooser.Id("Cafe", "ap", "bea"), false, 4, keyIs("")).candidate().auto());
    }

    @Test
    void aPasswordWhichStopsWorkingIsReportedOnceAndNotTriedAgain() {
        var known = new KnownNetworks();
        known.remember("Home", "ap", "ann", "secret");
        var first = known.judge(HOME, true, 4, keyIs("new"));
        assertTrue(first.broken());
        assertFalse(first.candidate().usable());
        known.changed(first.entry());
        var tried = new int[1];
        var again = known.judge(HOME, true, 4, key -> {
            tried[0]++;
            return "ok";
        });
        assertFalse(again.broken() || again.candidate().usable());
        assertEquals(0, tried[0]);
        assertTrue(known.entries().getFirst().changed(), "kept, and marked");
        known.remember("Home", "ap", "ann", "new");
        assertFalse(known.entries().getFirst().changed());
        assertEquals(1, known.entries().size());

        var tower = new NetworkChooser.Id("Home", "tower", "ann");
        assertFalse(known.judge(tower, true, 4, keyIs("another")).broken(), "it was saved for the access point");
    }

    @Test
    void atMostThirtyTwoTheLongestUnusedGoingFirst() {
        var known = new KnownNetworks();
        for (int i = 0; i < KnownNetworks.MAX; i++) known.remember("n" + i, "ap", "ann", "");
        known.used(known.find("n0", "ap", "ann"), "ap", "ann");
        known.remember("one more", "ap", "ann", "");
        assertEquals(KnownNetworks.MAX, known.entries().size());
        assertNull(known.find("n1", "ap", "ann"));
        assertEquals("n0", known.find("n0", "ap", "ann").ssid());
    }

    @Test
    void forgettingCanBeUndoneAndEverythingIsSaved() {
        var data = new PhoneData(UUID.randomUUID());
        var entry = data.wifi().remember("Home", "ap", "ann", "secret");
        data.wifi().auto(entry.id(), false);
        data.wifi().openNetworks(false);
        var gone = data.wifi().forget(entry.id());
        assertTrue(data.wifi().entries().isEmpty());
        data.wifi().restore(gone);
        var back = PhoneData.load(data.save()).wifi();
        assertEquals(data.wifi().entries(), back.entries());
        assertEquals("secret", back.entries().getFirst().key());
        assertFalse(back.entries().getFirst().auto());
        assertFalse(back.openNetworks());
        assertFalse(gone.toString().contains("secret"), "a password never ends up in a log by way of this");
    }

    @Test
    void aNetworkHandedToThePhoneLearnsItsOwnerWhenFirstJoined() {
        var loaded = PhoneData.load(new PhoneData(UUID.randomUUID()).save());
        assertTrue(loaded.wifi().entries().isEmpty());
        assertTrue(loaded.wifi().openNetworks(), "joining open networks stays on");

        loaded.wifi().remember("Home", "", "", "secret");
        var seen = loaded.wifi().judge(HOME, true, 4, keyIs("secret"));
        assertTrue(seen.candidate().usable() && seen.candidate().auto());
        loaded.wifi().used(seen.entry(), "ap", "ann");
        var bound = loaded.wifi().entries().getFirst();
        assertEquals("ann", bound.owner());
        assertNull(loaded.wifi().find("Home", "ap", "mallory"));
    }
}
