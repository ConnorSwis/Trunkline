package dev.trunkline.neoforge.client;

import dev.trunkline.platform.ClientPlatform;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.neoforge.network.PacketDistributor;

/** The NeoForge binding of {@link ClientPlatform}. */
final class NeoForgeClientPlatform implements ClientPlatform {
    @Override
    public boolean canSend(CustomPacketPayload.Type<?> type) {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.hasChannel(type);
    }

    @Override
    public void send(CustomPacketPayload payload) {
        var connection = Minecraft.getInstance().getConnection();
        if (connection == null) throw new IllegalStateException("Cannot send packets when not in game!");
        // NeoForge throws for a payload the server does not take; on Fabric such a server ignores it.
        if (connection.hasChannel(payload.type())) PacketDistributor.sendToServer(payload);
    }
}
