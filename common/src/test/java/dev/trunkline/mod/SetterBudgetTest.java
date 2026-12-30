package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.peripheral.ProgramAccess;
import org.junit.jupiter.api.Test;

/** The setters' budget: 40 changes at once, then 10 a second for each device. */
class SetterBudgetTest {
    private static int spendAll(ProgramAccess budget) {
        int spent = 0;
        try {
            while (spent < 1000) {
                budget.spend();
                spent++;
            }
        } catch (NetException e) {
            assertEquals("rate_limited", e.code);
        }
        return spent;
    }

    @Test
    void fortyAtOnceThenTenASecond() throws InterruptedException {
        var budget = new ProgramAccess();
        long start = System.nanoTime();
        int first = spendAll(budget);
        assertTrue(first >= 40 && first <= 40 + passed(start), "at once: " + first);
        assertThrows(NetException.class, budget::spend);
        // Another device has its own.
        new ProgramAccess().spend();
        Thread.sleep(500);
        int later = spendAll(budget);
        assertTrue(later >= 5 && first + later <= 40 + passed(start), "after half a second: " + later);
    }

    /** What has come back since {@code start}, rounded up. */
    private static int passed(long start) {
        return (int) ((System.nanoTime() - start) / 100_000_000L) + 1;
    }
}
