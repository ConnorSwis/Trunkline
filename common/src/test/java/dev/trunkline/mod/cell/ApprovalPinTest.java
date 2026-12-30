package dev.trunkline.mod.cell;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.cell.approve.ApprovalPin;
import dev.trunkline.mod.gui.phone.PhoneAction;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ApprovalPinTest {
    private static PhoneData withPin(String pin) {
        var data = new PhoneData(UUID.randomUUID());
        var salt = ApprovalPin.salt();
        data.setPin(salt, ApprovalPin.hash(pin, salt));
        return data;
    }

    @Test
    void onlyTheRightPinMatches() {
        var salt = ApprovalPin.salt();
        var hash = ApprovalPin.hash("4821", salt);
        assertTrue(ApprovalPin.matches("4821", salt, hash));
        assertFalse(ApprovalPin.matches("4822", salt, hash));
        assertFalse(ApprovalPin.matches("", salt, hash));
        for (var bad : new String[] { "123", "123456789", "12a4", "" }) assertFalse(ApprovalPin.wellFormed(bad), bad);
        assertTrue(ApprovalPin.wellFormed("12345678"));
    }

    @Test
    void waitsStartAfterFiveWrongTriesDoubleAndSurviveAReload() {
        var data = withPin("4821");
        long now = 1_000_000;
        for (int i = 0; i < 4; i++) {
            data.tryPin(now);
            assertEquals(0, data.pinWait(now));
        }
        data.tryPin(now);
        assertEquals(30, data.pinWait(now));
        assertEquals("pin_wait", assertThrows(NetException.class, () -> data.tryPin(now + 1000)).code);

        var back = PhoneData.load(data.save());
        assertEquals(30, back.pinWait(now));
        long time = now;
        for (int wait : new int[] { 60, 120, 240, 480, 960, 1920, 3600, 3600 }) {
            time += 3_600_000;
            back.tryPin(time);
            assertEquals(wait, back.pinWait(time));
        }
        back.pinPassed();
        assertEquals(0, back.pinWait(time));
        back.tryPin(time);
        assertEquals(0, back.pinWait(time), "the count starts again");
    }

    @Test
    void thePinIsKeptAsAHashOnlyAndOldDataHasNone() {
        var data = withPin("4821");
        var back = PhoneData.load(data.save());
        assertTrue(back.hasPin());
        var pin = back.tryPin(1);
        assertArrayEquals(ApprovalPin.hash("4821", pin.salt()), pin.hash());
        back.removePin();
        assertFalse(PhoneData.load(back.save()).hasPin());
    }

    @Test
    void actionsNeverPrintThePin() {
        for (PhoneAction action : new PhoneAction[] {
                new PhoneAction.AnswerConfirm("0123456789abcdef0123456789abcdef", true, "4821"),
                new PhoneAction.SetPin("4821", "9753") }) {
            var printed = action.toString();
            assertFalse(printed.contains("4821") || printed.contains("9753"), printed);
        }
    }
}
