package dev.trunkline.mod;

import dev.trunkline.mod.device.DevicePackets;
import dev.trunkline.mod.fax.FaxPackets;
import dev.trunkline.mod.gui.phone.page.PhonePagePackets;
import dev.trunkline.mod.gui.phone.PhonePackets;
import dev.trunkline.mod.gui.screen.ScreenPackets;
import dev.trunkline.mod.gui.services.ServicePackets;
import dev.trunkline.mod.net.CablePackets;
import dev.trunkline.mod.net.NotePackets;
import dev.trunkline.mod.persist.CountedPayloads;
import dev.trunkline.platform.PayloadSink;

/**
 * Every payload of the mod, once for both loaders. A new packet is declared in the {@code register(PayloadSink)}
 * of its packet class and handled on the client through {@code dev.trunkline.client.ClientPayloads}.
 */
public final class Payloads {
    private Payloads() {
    }

    public static void register(PayloadSink loader) {
        var sink = CountedPayloads.wrap(loader);
        ScreenPackets.register(sink);
        dev.trunkline.mod.gui.ControlPackets.register(sink);
        dev.trunkline.mod.gui.screen.FactsPackets.register(sink);
        dev.trunkline.mod.gui.LockedPackets.register(sink);
        NotePackets.register(sink);
        ServicePackets.register(sink);
        PhonePackets.register(sink); // with the mail, office and setup packets
        FaxPackets.register(sink);
        PhonePagePackets.register(sink);
        dev.trunkline.mod.locker.LockerPackets.register(sink);
        DevicePackets.register(sink);
        CablePackets.register(sink);
    }
}
