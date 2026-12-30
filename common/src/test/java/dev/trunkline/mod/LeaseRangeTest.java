package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.mod.gui.screen.LeaseRange;
import org.junit.jupiter.api.Test;

/** A port form's custom range follows the address range being typed. */
class LeaseRangeTest {
    @Test
    void aRangeInsideTheSubnetIsKept() {
        assertEquals(new LeaseRange("10.0.0.20", "10.0.0.30"),
                LeaseRange.within(Cidr.parse("10.0.0.1/24"), "10.0.0.20", "10.0.0.30"));
    }

    @Test
    void aRangeOfTheOldSubnetIsReplaced() {
        var moved = LeaseRange.within(Cidr.parse("10.45.0.1/24"), "10.0.0.20", "10.0.0.30");
        assertEquals(true, LeaseRange.inside(Cidr.parse("10.45.0.0/24"), moved.first()));
        assertEquals(true, LeaseRange.inside(Cidr.parse("10.45.0.0/24"), moved.last()));
    }

    @Test
    void oneEndOutsideOrUnreadableReplacesBoth() {
        var usual = LeaseRange.within(Cidr.parse("10.0.0.1/28"), "", "");
        assertEquals(usual, LeaseRange.within(Cidr.parse("10.0.0.1/28"), "10.0.0.5", "10.0.0.200"));
        assertEquals(usual, LeaseRange.within(Cidr.parse("10.0.0.1/28"), "10.0.0.", "10.0.0.9"));
    }
}
