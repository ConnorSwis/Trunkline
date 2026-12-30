package dev.trunkline.client;

import dev.trunkline.client.fax.FaxClient;
import dev.trunkline.client.locked.LockedClient;
import dev.trunkline.client.locker.LockerClient;
import dev.trunkline.client.phone.PhoneClient;
import dev.trunkline.client.screen.DeviceScreens;
import dev.trunkline.client.screen.ServiceClient;
import dev.trunkline.client.ui.DeviceNote;
import dev.trunkline.platform.ClientPayloadSink;

/** Every payload which the client handles. A new one is added to its screen class, which is listed here. */
final class ClientPayloads {
    private ClientPayloads() {
    }

    static void register(ClientPayloadSink sink) {
        CableClient.payloads(sink);
        DeviceNote.payloads(sink);
        DeviceScreens.payloads(sink);
        Controls.payloads(sink);
        ServiceClient.payloads(sink);
        PhoneClient.payloads(sink);
        FaxClient.payloads(sink);
        LockerClient.payloads(sink);
        LockedClient.payloads(sink);
    }
}
