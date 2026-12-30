package dev.trunkline.platform;

import java.util.function.Consumer;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Where shared client code declares what it does with each payload from the server. */
public interface ClientPayloadSink {
    /** The handler runs on the client thread. */
    <T extends CustomPacketPayload> void on(CustomPacketPayload.Type<T> type, Consumer<T> handler);
}
