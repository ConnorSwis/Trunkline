package dev.trunkline.neoforge.servertest;

import dev.trunkline.servertest.ServerTestMod;
import java.util.List;
import java.util.Set;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.registration.ChannelAttributes;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Registers the server test helper's commands on NeoForge. */
@Mod("trunkline_servertest")
public final class ServerTestNeoForge {
    public ServerTestNeoForge(IEventBus modBus) {
        ServerTestMod.announceWith(ServerTestNeoForge::announce);
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) -> ServerTestMod.register(event.getDispatcher()));
        // The helper's players have no client, so nothing was negotiated with them, and NeoForge disconnects such a
        // connection when a payload arrives on it. NeoForge's own set-up of a test connection stands in.
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player
                    && ChannelAttributes.getPayloadSetup(player.connection.getConnection()) == null) {
                NetworkRegistry.configureMockConnection(player.connection.getConnection());
            }
        });
    }

    private static String announce(ServerPlayer player, Connection connection, List<ResourceLocation> ids)
            throws ReflectiveOperationException {
        var method = ChannelAttributes.class.getDeclaredMethod("getOrCreateCommonChannels", Connection.class,
                ConnectionProtocol.class);
        method.setAccessible(true);
        @SuppressWarnings("unchecked")
        var set = (Set<Object>) method.invoke(null, connection, ConnectionProtocol.PLAY);
        set.addAll(ids);
        return "neoforge";
    }
}
