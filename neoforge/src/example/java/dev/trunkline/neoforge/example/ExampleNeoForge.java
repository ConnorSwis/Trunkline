package dev.trunkline.neoforge.example;

import dev.trunkline.example.EchoMod;
import net.minecraft.core.registries.Registries;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.registries.RegisterEvent;

/** Registers the API example's block and item on NeoForge. */
@Mod("trunkline_example")
public final class ExampleNeoForge {
    public ExampleNeoForge(IEventBus modBus) {
        // EchoMod makes its block when it is first touched, so nothing outside this event may name it.
        modBus.addListener((RegisterEvent event) -> {
            if (event.getRegistryKey().equals(Registries.BLOCK)) {
                event.register(Registries.BLOCK, EchoMod.ID, () -> EchoMod.BLOCK);
            } else if (event.getRegistryKey().equals(Registries.ITEM)) {
                event.register(Registries.ITEM, EchoMod.ID, EchoMod::item);
            }
        });
    }
}
