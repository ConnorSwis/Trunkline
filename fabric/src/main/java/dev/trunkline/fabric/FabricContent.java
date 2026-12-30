package dev.trunkline.fabric;

import dan200.computercraft.api.peripheral.PeripheralLookup;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.peripheral.PeripheralBlockEntity;
import dev.trunkline.platform.ContentSink;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.BlockEntityType;

/** Registers ModContent's objects and the peripheral lookup. */
final class FabricContent {
    private FabricContent() {
    }

    static void register() {
        ModContent.register(new ContentSink() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> void add(ResourceKey<? extends Registry<T>> registry, ResourceLocation id, T value) {
                // Looked up by name, because ComputerCraft's registries are not among vanilla's constants.
                Registry.register((Registry<T>) BuiltInRegistries.REGISTRY.get(registry.location()), id, value);
            }
        });
        ModContent.peripheralEntities().forEach(FabricContent::peripheral);
    }

    private static <T extends PeripheralBlockEntity> void peripheral(BlockEntityType<T> type) {
        PeripheralLookup.get().registerForBlockEntity((entity, side) -> entity.peripheral(), type);
    }
}
