package trunklineperf;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;

/** Fabric's entry of the benchmark probe. */
public final class FabricProbe implements ModInitializer {
    private final PerfProbe probe = new PerfProbe();

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            probe.start(server);
            // Registered this late so that it runs after every other mod's end-of-tick work.
            ServerTickEvents.END_SERVER_TICK.register(probe::tick);
        });
    }
}
