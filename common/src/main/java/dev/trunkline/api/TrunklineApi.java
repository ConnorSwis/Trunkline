package dev.trunkline.api;

import dev.trunkline.mod.net.NetworkService;
import net.minecraft.server.MinecraftServer;

/** The entry point. */
public final class TrunklineApi {
    public static final int VERSION = 1;

    private TrunklineApi() {
    }

    /**
     * The network of a running server. Available from the moment its worlds have loaded.
     *
     * @throws TrunklineException with code {@code unreachable} if this server has no working network
     */
    public static TrunklineNetwork get(MinecraftServer server) {
        var service = NetworkService.current();
        if (service == null || service.server() != server || service.engine() == null) {
            throw new TrunklineException("unreachable", "the network of this server is not available");
        }
        return new TrunklineNetwork(service);
    }
}
