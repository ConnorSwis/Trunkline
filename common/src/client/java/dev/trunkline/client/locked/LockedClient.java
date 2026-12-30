package dev.trunkline.client.locked;

import dev.trunkline.mod.gui.LockedPackets;
import dev.trunkline.platform.ClientPayloadSink;
import net.minecraft.client.Minecraft;

/** Shows the locked screen when the server asks for a password. */
public final class LockedClient {
    private LockedClient() {
    }

    public static void payloads(ClientPayloadSink sink) {
        sink.on(LockedPackets.Locked.TYPE, state -> {
            var client = Minecraft.getInstance();
            if (client.screen instanceof LockedScreen screen && screen.pos().equals(state.pos())) {
                screen.update(state);
            } else {
                client.setScreen(new LockedScreen(state));
            }
        });
    }
}
