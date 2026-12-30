package dev.trunkline.client.phone;

import dev.trunkline.mod.cell.web.PhoneTools;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhoneView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A tap on a phone action of a page. An installed app which may do it has it done; otherwise the phone's own screen
 * opens filled in, as for any page, and the person goes on from there.
 */
final class AppActions {
    private final CellScreen screen;

    AppActions(CellScreen screen) {
        this.screen = screen;
    }

    /** Whether this tap goes to the server to be done at once. */
    private static boolean direct(PhoneView.WebRow web, PhoneTools.Act act) {
        if (web.allowed() < 0 || (web.allowed() & act.needs()) != act.needs()) return false;
        return switch (act.verb()) {
            // A text without words, or a contact without its two parts, is written on the phone first.
            case "sms" -> !act.get("number").isBlank()
                    && !(act.get("body").isBlank() && act.get("text").isBlank());
            case "tel" -> !act.get("number").isBlank();
            case "contact" -> !act.get("number").isBlank() && !act.get("name").isBlank();
            default -> true;
        };
    }

    void link(String link) {
        run(link, new LinkedHashMap<>(), null);
    }

    /** {@code sent} runs when the phone has done it. */
    void run(String action, Map<String, String> fields, Runnable sent) {
        var web = screen.view().web();
        var act = PhoneTools.act(action, fields);
        if (act == null) return;
        if (direct(web, act)) {
            var named = new ArrayList<PhoneAction.Named>();
            fields.forEach((name, value) -> named.add(new PhoneAction.Named(name, value)));
            screen.send(new PhoneAction.AppAct(web.address(), action, List.copyOf(named)), sent, null);
            return;
        }
        var number = act.get("number");
        switch (act.verb()) {
            case "tel" -> screen.fillKeypad(number);
            case "sms" -> screen.fillText(number, act.get("body").isEmpty() ? act.get("text") : act.get("body"));
            case "contact" -> screen.fillContact(number, act.get("name"));
            case "block", "forward", "quiet" -> screen.go("calls", "");
            default -> screen.toast(PhoneShell.say("apps.denied"), false, null);
        }
    }
}
