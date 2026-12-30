package dev.trunkline.client;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.screen.NetScreen;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Toggle;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.mod.gui.ControlPackets;
import dev.trunkline.platform.ClientPayloadSink;
import dev.trunkline.platform.ClientPlatform;
import io.wispforest.owo.ui.container.FlowLayout;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

/** What the server last said about who controls a device, for the screens which show it. */
public final class Controls {
    private static final Map<BlockPos, ControlPackets.Control> KNOWN = new HashMap<>();

    private Controls() {
    }

    public static void payloads(ClientPayloadSink sink) {
        sink.on(ControlPackets.Control.TYPE, control -> {
            var old = KNOWN.put(control.pos(), control);
            if (!control.equals(old) && Minecraft.getInstance().screen instanceof NetScreen<?> screen
                    && screen.pos().equals(control.pos())) {
                screen.controlChanged();
            }
        });
    }

    /** What is known about the device; nothing protected, nothing managed, until the server says. */
    public static ControlPackets.Control of(BlockPos pos) {
        var known = KNOWN.get(pos);
        return known != null ? known : new ControlPackets.Control(pos, false, false, false, false, false, "");
    }

    /** The switch "Only the owner can remove it", as every page with a password has it. */
    public static FlowLayout keepCard(BlockPos pos, int accent) {
        var control = of(pos);
        var card = Ui.card();
        var row = Ui.row();
        var words = Ui.stretch();
        words.child(Txt.wrapped(t("keep.title"), Theme.TEXT).atMost(2));
        words.child(Txt.wrapped(t(control.managed() ? "keep.managed" : control.keep() ? "keep.on" : "keep.off"),
                Theme.MUTED).atMost(3));
        row.child(words);
        var toggle = new Toggle(control.keep(), accent,
                on -> ClientPlatform.get().send(new ControlPackets.SetKeep(pos, on)));
        toggle.id("keep");
        toggle.enabled(control.owner() && !control.managed());
        toggle.tooltip(t("keep.tip"));
        row.child(toggle);
        card.child(row);
        return card;
    }
}
