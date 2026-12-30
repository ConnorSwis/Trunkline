package dev.trunkline.neoforge.client;

import dan200.computercraft.api.client.turtle.RegisterTurtleModellersEvent;
import dan200.computercraft.api.client.turtle.TurtleUpgradeModeller;
import dan200.computercraft.api.turtle.ITurtleUpgrade;
import dan200.computercraft.api.upgrades.UpgradeType;
import dev.trunkline.client.ClientLifecycle;
import dev.trunkline.platform.MenuScreenSink;
import dev.trunkline.platform.TurtleModellerSink;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/** Keys, client tick, HUD, join and leave, item use, menu screens and the turtle modeller. */
final class NeoForgeClientEvents {
    private NeoForgeClientEvents() {
    }

    static void register(IEventBus modBus, IEventBus gameBus) {
        modBus.addListener((RegisterKeyMappingsEvent event) -> ClientLifecycle.keys().forEach(event::register));
        modBus.addListener((RegisterMenuScreensEvent event) -> ClientLifecycle.menuScreens(new MenuScreenSink() {
            @Override
            public <M extends AbstractContainerMenu, S extends Screen & MenuAccess<M>> void add(
                    MenuType<? extends M> type, Factory<M, S> factory) {
                event.register(type, factory::create);
            }
        }));
        modBus.addListener((RegisterTurtleModellersEvent event) ->
                ClientLifecycle.turtleModellers(new TurtleModellerSink() {
                    @Override
                    public <T extends ITurtleUpgrade> void add(
                            UpgradeType<T> type, TurtleUpgradeModeller<T> modeller) {
                        event.register(type, modeller);
                    }
                }));

        gameBus.addListener((ClientTickEvent.Post event) -> ClientLifecycle.tick(Minecraft.getInstance()));
        gameBus.addListener((RenderGuiEvent.Post event) -> ClientLifecycle.hud(event.getGuiGraphics()));
        gameBus.addListener((ClientPlayerNetworkEvent.LoggingIn event) -> ClientLifecycle.joined());
        gameBus.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> ClientLifecycle.left());
        // The game still tells the server about the click, as on Fabric.
        gameBus.addListener((PlayerInteractEvent.RightClickItem event) -> {
            var result = ClientLifecycle.useItem(event.getEntity(), event.getLevel(), event.getHand());
            if (result == InteractionResult.PASS) return;
            event.setCancellationResult(result);
            event.setCanceled(true);
        });
    }
}
