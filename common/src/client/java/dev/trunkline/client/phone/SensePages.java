package dev.trunkline.client.phone;

import dev.trunkline.client.ui.Btn;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.client.ui.Txt;
import dev.trunkline.mod.cell.web.Senses;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhoneView;
import io.wispforest.owo.ui.container.FlowLayout;
import java.util.List;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import static dev.trunkline.client.phone.PhoneShell.lit;
import static dev.trunkline.client.phone.PhoneShell.say;

/**
 * The fields of a web page which ask the phone for something it can sense. Nothing is read until the holder
 * presses the field's button, and nothing is kept for sending until they have seen it and agreed.
 */
final class SensePages {
    private final CellScreen screen;
    /** The field whose value was asked for, as its control id, and the serial it had then. */
    private String asked = "";
    private int before;

    SensePages(CellScreen screen) {
        this.screen = screen;
    }

    /** The forms without what was sensed, so that a new reading does not empty the rest of the form. */
    static String shape(List<PhoneView.FormRow> forms) {
        var out = new StringBuilder();
        for (var form : forms) {
            for (var field : form.fields()) {
                out.append(Senses.is(field.type()) ? field.name() + ' ' + field.type() : field.toString()).append(';');
            }
            out.append('/');
        }
        return out.toString();
    }

    private static PhoneView.FieldRow at(PhoneView.WebRow web, int form, int field) {
        if (form < 0 || form >= web.forms().size()) return null;
        var fields = web.forms().get(form).fields();
        return field < 0 || field >= fields.size() ? null : fields.get(field);
    }

    void field(FlowLayout page, PhoneView.WebRow web, int formIndex, int fieldIndex, Component label,
            Map<String, String> form) {
        var field = at(web, formIndex, fieldIndex);
        var id = "f" + formIndex + "-" + fieldIndex;
        if (label != null) page.child(Txt.line(label, Theme.MUTED));
        var shared = form.getOrDefault(id, "");
        // A reading which was replaced is not the one agreed to.
        if (!shared.isEmpty() && !shared.equals(Senses.value(field.value()))) {
            form.remove(id);
            shared = "";
        }
        if (!shared.isEmpty()) {
            var card = PhoneShell.card();
            card.child(PhoneShell.words(say("sense.will_send"), Theme.GOOD));
            card.child(PhoneShell.words(describe(field.type(), shared), Theme.TEXT));
            page.child(card);
            page.child(screen.button(id + "-remove", say("sense.remove"), Icon.CLOSE, Btn.Style.NORMAL, () -> {
                form.remove(id);
                screen.rebuildBody();
            }));
            return;
        }
        page.child(screen.button(id, say("sense." + field.type()), Icon.PLUS, Btn.Style.NORMAL, () -> {
            asked = id;
            before = Senses.serial(field.value());
            screen.send(new PhoneAction.Sense(web.address(), formIndex, fieldIndex));
        }));
    }

    /** A new view: if the value asked for is in it, shows it and asks whether it may be sent. */
    void arrived(PhoneView.WebRow web, Map<String, String> form) {
        if (asked.isEmpty()) return;
        var parts = asked.substring(1).split("-");
        var field = at(web, Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
        if (field == null || !Senses.is(field.type())) {
            asked = "";
            return;
        }
        int serial = Senses.serial(field.value());
        if (serial == 0 || serial == before) return;
        var id = asked;
        asked = "";
        var value = Senses.value(field.value());
        // The site which receives the form, which need not be the one on screen.
        var site = Senses.site(field.value());
        boolean open = site.startsWith("http://");
        var host = open ? site.substring(7) : site;
        screen.sheet(box -> {
            box.child(PhoneShell.words(say("sense.ask", lit(host)), Theme.TEXT));
            var card = PhoneShell.card();
            card.child(PhoneShell.words(describe(field.type(), value), Theme.TEXT));
            box.child(card);
            box.child(PhoneShell.words(say("sense.sent_when"), Theme.MUTED));
            if (open) box.child(PhoneShell.words(say("sense.open"), Theme.WARN));
            if (field.type().equals(Senses.ITEM)) {
                box.child(PhoneShell.words(say("sense.item.hand"), Theme.MUTED));
            }
            box.child(screen.button("sense-yes", say("sense.yes"), null, Btn.Style.PRIMARY, () -> {
                screen.closeSheet();
                form.put(id, value);
                screen.rebuildBody();
            }));
            box.child(screen.button("sense-no", Theme.t("cancel"), null, Btn.Style.NORMAL, screen::closeSheet));
        });
    }

    /** What a value says, in words. */
    static Component describe(String type, String value) {
        if (type.equals(Senses.LOCATION)) {
            var parts = value.split(",", 4);
            if (parts.length == 4) {
                return say("sense.value.location", lit(parts[0]), lit(parts[1]), lit(parts[2]), lit(parts[3]));
            }
        } else if (type.equals(Senses.SIGNAL)) {
            int strength = value.lastIndexOf(',');
            int kind = strength < 0 ? -1 : value.lastIndexOf(',', strength - 1);
            if (kind >= 0) {
                if (value.substring(kind + 1, strength).equals("none")) return say("sense.value.no_signal");
                return say("sense.value.signal", lit(value.substring(0, kind)),
                        say(value.substring(kind + 1, strength).equals("tower") ? "networks.tower"
                                : "networks.ap"), lit(value.substring(strength + 1)));
            }
        } else if (type.equals(Senses.ITEM)) {
            int comma = value.lastIndexOf(',');
            var item = comma < 0 ? null : ResourceLocation.tryParse(value.substring(0, comma));
            if (item != null) {
                if (value.substring(comma + 1).equals("0")) return say("sense.value.no_item");
                return say("sense.value.item", BuiltInRegistries.ITEM.get(item).getDescription(),
                        lit(value.substring(comma + 1)), lit(item.toString()));
            }
        }
        return lit(value);
    }
}
