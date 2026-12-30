package dev.trunkline.client.locker;

import dev.trunkline.mod.locker.LockerPackets;
import dev.trunkline.mod.locker.LockerView;
import dev.trunkline.platform.ClientPayloadSink;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

/** The client side of the locker's screens: the keypad first, the six slots behind Manage. */
public final class LockerClient {
    private LockerClient() {
    }

    public static void payloads(ClientPayloadSink sink) {
        sink.on(LockerPackets.State.TYPE, state -> {
            var client = Minecraft.getInstance();
            var view = state.view();
            if (client.screen instanceof LockerScreen screen && screen.pos().equals(state.pos())) {
                if (state.open() && !view.manage()) {
                    // Lock now: back to the keypad, whose session a goodbye would end.
                    screen.keypadOnTop = true;
                    client.setScreen(keypad(state.pos(), view));
                } else {
                    screen.update(view);
                }
            } else if (client.screen instanceof KeypadScreen screen && screen.pos().equals(state.pos())) {
                if (state.open() && view.manage()) {
                    screen.replaced = true;
                    client.setScreen(new LockerScreen(state.pos(), view));
                } else {
                    screen.update(view);
                }
            } else if (state.open()) {
                if (view.manage()) {
                    client.setScreen(new LockerScreen(state.pos(), view));
                } else {
                    client.setScreen(keypad(state.pos(), view));
                }
            }
        });
    }

    private static KeypadScreen keypad(BlockPos pos, LockerView view) {
        var keypad = new KeypadScreen(pos, view.message(), null);
        keypad.ownerPage = view.passwordSet();
        return keypad;
    }
}
