package dev.trunkline.platform;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;

/**
 * Where shared client code names the screen of each menu. Vanilla's own registration method and constructor
 * interface are not public, so the loaders adapt: {@code theirs.register(type, factory::create)}.
 */
public interface MenuScreenSink {
    <M extends AbstractContainerMenu, S extends Screen & MenuAccess<M>> void add(MenuType<? extends M> type,
            Factory<M, S> factory);

    @FunctionalInterface
    interface Factory<M extends AbstractContainerMenu, S extends Screen & MenuAccess<M>> {
        S create(M menu, Inventory inventory, Component title);
    }
}
