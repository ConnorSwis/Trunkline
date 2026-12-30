package dev.trunkline.neoforge;

import dan200.computercraft.api.peripheral.PeripheralCapability;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.peripheral.PeripheralBlockEntity;
import dev.trunkline.platform.ContentSink;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.items.wrapper.InvWrapper;
import net.neoforged.neoforge.items.wrapper.SidedInvWrapper;
import net.neoforged.neoforge.registries.RegisterEvent;

/** Registers ModContent's objects in RegisterEvent, and the block capabilities. */
final class NeoForgeContent {
    private NeoForgeContent() {
    }

    static void register(IEventBus modBus) {
        modBus.addListener(RegisterEvent.class, NeoForgeContent::content);
        modBus.addListener(RegisterCapabilitiesEvent.class, NeoForgeContent::capabilities);
    }

    /**
     * Fired once for each registry, all of them open from the first on: ModContent is first touched here. The event
     * takes only what belongs to its own registry.
     */
    private static void content(RegisterEvent event) {
        ModContent.register(new ContentSink() {
            @Override
            public <T> void add(ResourceKey<? extends Registry<T>> registry, ResourceLocation id, T value) {
                event.register(registry, id, () -> value);
            }
        });
    }

    private static void capabilities(RegisterCapabilitiesEvent event) {
        ModContent.peripheralEntities().forEach(type -> peripheral(event, type));
        ModContent.inventoryEntities().forEach(type -> inventory(event, type));
    }

    private static <T extends BlockEntity> void inventory(RegisterCapabilitiesEvent event, BlockEntityType<T> type) {
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK, type, (entity, side) ->
                side != null && entity instanceof WorldlyContainer sided
                        ? new SidedInvWrapper(sided, side) : new InvWrapper((Container) entity));
    }
    /** NeoForge drops cached capabilities itself when a block entity is placed, removed or unloaded. */
    private static <T extends PeripheralBlockEntity> void peripheral(RegisterCapabilitiesEvent event,
            BlockEntityType<T> type) {
        event.registerBlockEntity(PeripheralCapability.get(), type, (entity, side) -> entity.peripheral());
    }
}
