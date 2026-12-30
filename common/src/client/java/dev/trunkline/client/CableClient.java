package dev.trunkline.client;

import dev.trunkline.mod.device.CableGuard;
import dev.trunkline.mod.net.CablePackets;
import dev.trunkline.platform.ClientPayloadSink;

/** Remembers the refusals the server sends, for mining. */
final class CableClient {
    private CableClient() {
    }

    static void payloads(ClientPayloadSink sink) {
        sink.on(CablePackets.Refused.TYPE, refused -> CableGuard.refusedHere(refused.pos()));
    }
}
