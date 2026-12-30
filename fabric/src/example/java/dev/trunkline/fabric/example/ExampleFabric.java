package dev.trunkline.fabric.example;

import dev.trunkline.example.EchoMod;
import net.fabricmc.api.ModInitializer;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;

/** Registers the API example's block and item on Fabric. */
public final class ExampleFabric implements ModInitializer {
    @Override
    public void onInitialize() {
        Registry.register(BuiltInRegistries.BLOCK, EchoMod.ID, EchoMod.BLOCK);
        Registry.register(BuiltInRegistries.ITEM, EchoMod.ID, EchoMod.item());
    }
}
