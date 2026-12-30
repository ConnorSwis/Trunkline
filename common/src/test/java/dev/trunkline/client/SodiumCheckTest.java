package dev.trunkline.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SodiumCheckTest {
    @Test
    void onlySodiumBeforeSixNeedsIndium() {
        assertTrue(SodiumCheck.needsIndium("0.5.11+mc1.21.1"));
        assertTrue(SodiumCheck.needsIndium("0.5.8"));
        assertFalse(SodiumCheck.needsIndium("0.6.0+mc1.21.1"));
        assertFalse(SodiumCheck.needsIndium("0.6.0-beta.2+mc1.21.1"));
        assertFalse(SodiumCheck.needsIndium("1.0.0"));
        assertFalse(SodiumCheck.needsIndium("unknown"));
    }
}
