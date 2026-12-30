package trunklineperf;

import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** NeoForge's entry of the benchmark probe. */
@Mod("trunklineperf")
public final class NeoForgeProbe {
    private final PerfProbe probe = new PerfProbe();

    public NeoForgeProbe() {
        NeoForge.EVENT_BUS.addListener(ServerStartedEvent.class, event -> {
            probe.start(event.getServer());
            // Lowest priority and registered this late: after every other mod's end-of-tick work.
            NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, ServerTickEvent.Post.class,
                    tick -> probe.tick(tick.getServer()));
        });
    }
}
