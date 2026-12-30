package dev.trunkline.client.screen;

import dev.trunkline.mod.gui.screen.RouterView;
import dev.trunkline.mod.gui.screen.ScreenPackets;
import dev.trunkline.mod.gui.screen.SwitchView;
import dev.trunkline.platform.ClientPayloadSink;
import dev.trunkline.platform.Platform;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** Opens and updates the screens the server describes. Delivered on the client thread. */
public final class DeviceScreens {
    private DeviceScreens() {
    }

    public static void payloads(ClientPayloadSink sink) {
        sink.on(ScreenPackets.State.TYPE, state -> {
            var client = Minecraft.getInstance();
            if (client.screen instanceof NetScreen<?> screen && screen.pos().equals(state.view().pos())) {
                screen.update(state.view());
            } else if (state.open()) {
                client.setScreen(switch (state.view()) {
                    case RouterView router -> new RouterGui(router);
                    case SwitchView device -> new SwitchGui(device);
                    case dev.trunkline.mod.gui.screen.RadioView radio -> new RadioGui(radio);
                    case dev.trunkline.mod.gui.screen.BackboneView backbone -> new BackboneGui(backbone);
                    case dev.trunkline.mod.gui.screen.NicView nic -> new NicGui(nic);
                    case dev.trunkline.mod.gui.screen.TapView tap -> new TapGui(tap);
                    case dev.trunkline.mod.gui.screen.RelayView relay -> new RelayGui(relay);
                });
            }
        });
        sink.on(ScreenPackets.Answer.TYPE, answer -> {
            if (Minecraft.getInstance().screen instanceof NetScreen<?> screen) screen.answer(answer);
        });
    }

    /**
     * A client without the screen library is told so instead of crashing when a screen opens. Only Fabric can get
     * here without it, so the version named is Fabric's: NeoForge's metadata requires the library.
     */
    public static void requireLibrary() {
        if (!Platform.get().isModLoaded("owo")) {
            throw new IllegalStateException("Trunkline needs the mod owo-lib (owo) on the client for its screens. "
                    + "Install owo-lib 0.12.15.4+1.21 from Modrinth into the mods folder.");
        }
    }
}
