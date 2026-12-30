package dev.trunkline.client.screen;

import dev.trunkline.mod.gui.services.ServicePackets;
import dev.trunkline.mod.gui.services.ServiceView;
import dev.trunkline.platform.ClientPayloadSink;
import net.minecraft.client.Minecraft;

/** Opens and updates the registry, rack and analyzer screens. Delivered on the client thread. */
public final class ServiceClient {
    private ServiceClient() {
    }

    public static void payloads(ClientPayloadSink sink) {
        sink.on(ServicePackets.State.TYPE, state -> {
            var client = Minecraft.getInstance();
            if (client.screen instanceof ServiceGui<?> screen && screen.shows(state.view())) {
                screen.update(state.view());
            } else if (state.open()) {
                client.setScreen(switch (state.view()) {
                    case ServiceView.Registry registry -> new RegistryGui(registry);
                    case ServiceView.Rack rack -> new RackGui(rack);
                    case ServiceView.Report report -> new AnalyzerGui(report);
                });
            }
        });
        sink.on(ServicePackets.Answer.TYPE, answer -> {
            if (Minecraft.getInstance().screen instanceof ServiceGui<?> screen) screen.answer(answer);
        });
    }
}
