package dev.trunkline.neoforge;

import dev.trunkline.core.Trunkline;
import dev.trunkline.mod.Lifecycle;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.platform.Platform;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;

/** NeoForge's entry point, on both sides; constructed before the client's (TrunklineNeoForgeClient). */
@Mod(TrunklineMod.ID)
public final class TrunklineNeoForge {
    public TrunklineNeoForge(IEventBus modBus) {
        Platform.bind(new NeoForgePlatform());
        NeoForgeContent.register(modBus);
        NeoForgePayloads.register(modBus);
        NeoForgeVersionCheck.register(modBus);
        NeoForgeEvents.register(NeoForge.EVENT_BUS);
        modBus.addListener((FMLCommonSetupEvent event) -> event.enqueueWork(() -> {
            Lifecycle.setup();
            TrunklineMod.LOG.info("Trunkline initialised (Lua API version {})", Trunkline.API_VERSION);
        }));
    }
}
