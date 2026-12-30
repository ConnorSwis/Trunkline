package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class VersionCheckTest {
    @Test
    void theSameVersionJoinsAndAnotherIsToldBoth() {
        assertNull(VersionCheck.refusal("0.4.0-dev.1", "0.4.0-dev.1"));
        assertNull(VersionCheck.refusal("0.4.0-Dev.1+x", VersionCheck.inChannel("0.4.0-Dev.1+x")));
        var other = VersionCheck.refusal("0.4.0-dev.1", "0.4.0-dev.2");
        assertTrue(other.contains("0.4.0-dev.1") && other.contains("0.4.0-dev.2"), other);
        assertTrue(VersionCheck.refusal("0.4.0-dev.1", null).contains("needs Trunkline 0.4.0-dev.1"));
    }

    @Test
    void aVersionFitsIntoAChannelName() {
        assertEquals("0.4.0-dev.1_build", VersionCheck.inChannel("0.4.0-dev.1+Build"));
    }
}
