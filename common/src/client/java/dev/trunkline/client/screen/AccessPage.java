package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Toggle;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.client.ui.Ui;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.WaitingDevice;
import io.wispforest.owo.ui.container.FlowLayout;
import io.wispforest.owo.ui.core.Sizing;
import java.util.List;
import java.util.Locale;
import net.minecraft.network.chat.Component;

/** Who gets through a router or switch and who may open it: device approval and the password. */
final class AccessPage {
    private AccessPage() {
    }

    static void build(NetScreen<?> screen, FlowLayout body, int accent, boolean approval,
            List<WaitingDevice> waiting, int approved, boolean passwordSet, boolean homeOnly) {
        var card = Ui.card();
        var row = Ui.row();
        var words = Ui.stretch();
        words.child(Txt.line(t("access.approval"), Theme.TEXT).horizontalSizing(Sizing.fill(100)));
        words.child(Txt.wrapped(t(approval ? "access.approval.on" : "access.approval.off"), Theme.MUTED).atMost(3));
        row.child(words);
        var toggle = new Toggle(approval, accent, on -> screen.send(new ScreenAction.SetApproval(on)));
        toggle.id("approval");
        toggle.tooltip(t("access.approval.tip"));
        row.child(toggle);
        card.child(row);
        if (approval) card.child(Txt.line(t("access.approved", approved), Theme.GOOD).horizontalSizing(Sizing.fill(100)));
        body.child(card);
        if (!homeOnly) screen.passwordSection(body, passwordSet);
        if (!approval && waiting.isEmpty()) return;
        body.child(Ui.heading(t("access.waiting", waiting.size())));
        if (waiting.isEmpty()) body.child(Ui.note(Icon.CHECK, t("access.waiting.none"), Theme.GOOD));
        for (var device : waiting) {
            var kind = t("access.kind." + (device.house() ? "house" : device.kind().toLowerCase(Locale.ROOT)));
            Component name = device.name().isEmpty() ? kind : Component.literal(device.name());
            var approve = Ui.button("approve-" + device.id(), t("access.approve"), Icon.CHECK, Btn.Style.PRIMARY,
                    accent, () -> screen.send(new ScreenAction.ApproveDevice(device.id())));
            var refuse = Ui.button("refuse-" + device.id(), t("access.refuse"), null, Btn.Style.GHOST, accent,
                    () -> screen.send(new ScreenAction.RefuseDevice(device.id())));
            // What tells two of a kind apart: whose it is and where it hangs.
            var facts = new java.util.ArrayList<Component>();
            // The kind is already the title of a device without a name.
            if (!device.name().isEmpty()) facts.add(kind);
            if (!device.owner().isEmpty()) facts.add(Component.literal(device.owner()));
            if (device.side() >= 0) facts.add(NetScreen.sideName(device.side()));
            facts.add(ServiceGui.duration(device.seconds()));
            body.child(Ui.listRow(device.house() ? Icon.HOME : icon(device.kind()), Theme.LIGHT_SETUP, name,
                    NetScreen.joined(facts.toArray(Component[]::new)), Theme.MUTED, List.of(refuse, approve)));
        }
    }

    private static Icon icon(String kind) {
        return switch (kind) {
            case "PHONE" -> Icon.PHONE;
            case "ROUTER" -> Icon.ROUTER;
            case "LOCKER" -> Icon.LOCK;
            case "NIC" -> Icon.COMPUTER;
            default -> Icon.PLUG;
        };
    }
}
