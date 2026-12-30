package dev.trunkline.fabric;

import dev.trunkline.core.Trunkline;
import dev.trunkline.mod.Lifecycle;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.platform.Platform;
import net.fabricmc.api.ModInitializer;

/** Fabric's entry point: binds the platform, registers, and hooks the shared methods to Fabric's events. */
public final class TrunklineFabric implements ModInitializer {
    @Override
    public void onInitialize() {
        Platform.bind(new FabricPlatform());
        Lifecycle.setup();
        FabricContent.register();
        FabricPayloads.register();
        FabricVersionCheck.register();
        FabricEvents.register();
        TrunklineMod.LOG.info("Trunkline initialised (Lua API version {})", Trunkline.API_VERSION);
    }
}
