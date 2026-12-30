package dev.trunkline.mod.net;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.trunkline.core.engine.BackboneBudget.Mode;
import org.junit.jupiter.api.Test;

class CarrierSetupTest {
    @Test
    void theBackboneIsLimitedUnlessOff() {
        assertEquals(Mode.LIMITED, CarrierSetup.mode("limited", true));
        assertEquals(Mode.OFF, CarrierSetup.mode("off", true));
        assertEquals(Mode.OFF, CarrierSetup.mode("limited", false), "the old switch still turns it off");
    }
}
