package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class FaultsTest {
    @Test
    void aFailingPartStopsNothingElse() {
        var ran = new AtomicInteger();
        for (int tick = 0; tick < 3; tick++) {
            assertFalse(Faults.run("bad part", () -> {
                throw new IllegalArgumentException("a bad device");
            }));
            assertTrue(Faults.run("good part", ran::incrementAndGet));
        }
        assertEquals(3, ran.get());
    }
}
