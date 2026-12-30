package dev.trunkline.client.phone;

import dev.trunkline.mod.gui.phone.page.AppsView;
import dev.trunkline.mod.gui.phone.page.PageView;
import dev.trunkline.mod.gui.phone.page.PhonePagePackets;
import dev.trunkline.mod.gui.phone.page.SimView;
import dev.trunkline.mod.gui.phone.page.SuggestView;
import dev.trunkline.platform.ClientPayloadSink;
import net.minecraft.client.Minecraft;

/**
 * The sections of the phone's view which are sent on their own. Each arrival replaces that section of that phone
 * and leaves the others; packets arrive in order, so the last one is the newest.
 */
final class PageViews {
    /** What one phone was last told; a section which never arrived is null. */
    static final class Sections {
        SimView sim;
        AppsView apps;
        SuggestView suggest;
    }

    private static final PhoneCache<Sections> VIEWS = new PhoneCache<>();

    private PageViews() {
    }

    static void payloads(ClientPayloadSink sink) {
        sink.on(PhonePagePackets.State.TYPE, packet -> {
            put(packet.phone(), packet.view());
            if (Minecraft.getInstance().screen instanceof CellScreen open
                    && open.view().phone().equals(packet.phone())) {
                open.pageArrived(packet.view());
            }
        });
    }

    static void put(String phone, PageView view) {
        var sections = VIEWS.computeIfAbsent(phone, id -> new Sections());
        switch (view) {
            case SimView sim -> sections.sim = sim;
            case AppsView apps -> sections.apps = apps;
            case SuggestView suggest -> sections.suggest = suggest;
        }
    }

    /** Never null; nothing is added for a phone which was told nothing. */
    static Sections of(String phone) {
        var out = VIEWS.get(phone);
        return out == null ? new Sections() : out;
    }

    static void forget() {
        VIEWS.clear();
    }
}
