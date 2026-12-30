package dev.trunkline.fabric.shots;

import dev.trunkline.shots.Harness;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.itemgroup.v1.FabricCreativeInventoryScreen;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;

/** Fabric's side of the client harness. */
public final class ShotsFabric implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        Harness.start((screen, tab) -> {
            var paged = FabricCreativeInventoryScreen.class.cast(screen);
            return "page=" + paged.getPage(tab) + " current=" + paged.getCurrentPage();
        });
        ClientLifecycleEvents.CLIENT_STARTED.register(Harness::started);
        ClientTickEvents.END_CLIENT_TICK.register(Harness::tick);
        ClientReceiveMessageEvents.GAME.register(Harness::message);
        ClientReceiveMessageEvents.CHAT.register(
                (message, signed, sender, params, time) -> Harness.message(message, false));
    }
}
