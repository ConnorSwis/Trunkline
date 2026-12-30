package dev.trunkline.mod.cell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

class SimSetupTest {
    private static final SimSetup FULL = new SimSetup("Alice", List.of(new SimSetup.Wifi("Town", "pass-word")),
            "https://town.craft", List.of(new SimSetup.Contact("Shop", "100")), List.of("dial.town.craft"));

    @Test
    void whatIsWrittenIsReadBack() {
        assertEquals(FULL, SimSetup.load(FULL.save()));
    }

    @Test
    void aCardFromBeforeThereWasASetupHasNone() {
        assertEquals(SimSetup.NONE, SimSetup.load(new CompoundTag()));
    }

    @Test
    void noPasswordIsPrinted() {
        assertFalse((FULL + FULL.wifi().toString()).contains("pass-word"));
    }
}
