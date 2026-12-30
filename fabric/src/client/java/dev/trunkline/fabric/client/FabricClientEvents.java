package dev.trunkline.fabric.client;

import dan200.computercraft.api.client.FabricComputerCraftAPIClient;
import dan200.computercraft.api.client.turtle.TurtleUpgradeModeller;
import dan200.computercraft.api.turtle.ITurtleUpgrade;
import dan200.computercraft.api.upgrades.UpgradeType;
import dev.trunkline.client.ClientLifecycle;
import dev.trunkline.platform.MenuScreenSink;
import dev.trunkline.platform.TurtleModellerSink;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;

/** Keys, client tick, HUD, join and leave, item use, menu screens and the turtle modeller. */
final class FabricClientEvents {
    private FabricClientEvents() {
    }

    static void register() {
        ClientLifecycle.keys().forEach(KeyBindingHelper::registerKeyBinding);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> ClientLifecycle.left());
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> ClientLifecycle.joined());
        ClientTickEvents.END_CLIENT_TICK.register(ClientLifecycle::tick);
        HudRenderCallback.EVENT.register((graphics, delta) -> ClientLifecycle.hud(graphics));
        ClientLifecycle.menuScreens(new MenuScreenSink() {
            @Override
            public <M extends AbstractContainerMenu, S extends Screen & MenuAccess<M>> void add(
                    MenuType<? extends M> type, Factory<M, S> factory) {
                MenuScreens.register(type, factory::create);
            }
        });
        UseItemCallback.EVENT.register((player, level, hand) -> new InteractionResultHolder<>(
                ClientLifecycle.useItem(player, level, hand), player.getItemInHand(hand)));
        ClientLifecycle.turtleModellers(new TurtleModellerSink() {
            @Override
            public <T extends ITurtleUpgrade> void add(UpgradeType<T> type, TurtleUpgradeModeller<T> modeller) {
                FabricComputerCraftAPIClient.registerTurtleUpgradeModeller(type, modeller);
            }
        });
    }
}
