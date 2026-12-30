package dev.trunkline.mod.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GrantBudgetTest {
    private final GrantBudget<String> budget = new GrantBudget<>();

    private int grantsAt(String block, long tick) {
        int granted = 0;
        while (granted < 10_000 && budget.room(block, tick)) {
            budget.used(block, tick);
            granted++;
        }
        return granted;
    }

    @Test
    void aBurstThenOneASecondForEachBlockByItself() {
        assertEquals(GrantBudget.BURST, grantsAt("a", 100));
        assertEquals(GrantBudget.BURST, grantsAt("b", 100));
        assertFalse(budget.room("a", 100 + GrantBudget.REFILL_TICKS - 1));
        assertEquals(1, grantsAt("a", 100 + GrantBudget.REFILL_TICKS));
        assertEquals(5, grantsAt("a", 100 + 6 * GrantBudget.REFILL_TICKS));
        // A long rest gives a full burst and no more.
        assertEquals(GrantBudget.BURST, grantsAt("a", 1_000_000));
        assertTrue(budget.room("c", 0));
    }
}
