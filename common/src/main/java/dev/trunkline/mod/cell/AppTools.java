package dev.trunkline.mod.cell;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.cell.web.PhoneTools;
import dev.trunkline.mod.cell.web.WebApps;
import dev.trunkline.mod.cell.web.WebPage;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

/**
 * Carries out one phone action an installed app's page offers and the person tapped. The caller has checked the page
 * and the permission; everything here is what the phone's own screens do, with their own checks.
 */
final class AppTools {
    private AppTools() {
    }

    /** Whether the page on screen has a link or a form of this kind. */
    static boolean offers(WebPage page, String verb) {
        var prefix = verb.equals("tel") || verb.equals("sms") ? verb + ":" : "trunkline:" + verb;
        return page.forms().stream().anyMatch(f -> f.action().startsWith(prefix))
                || page.blocks().stream().flatMap(b -> b.spans().stream())
                        .anyMatch(s -> s.link() != null && s.link().startsWith(prefix));
    }

    static void act(CellService phones, ServerPlayer player, UUID phone, WebApps apps, String app,
            PhoneTools.Act act) {
        switch (act.verb()) {
            case "tel" -> phones.dial(player, phone, act.get("number"));
            case "sms" -> {
                var text = act.get("body").isEmpty() ? act.get("text") : act.get("body");
                if (text.isBlank()) throw new NetException("invalid", "write something first");
                apps.takeText(phone, app);
                phones.send(player, phone, act.get("number"), text);
            }
            case "contact" -> phones.saveContact(player, phone, new PhoneData.Contact(number(act.get("id")),
                    act.get("name"), act.get("number"), act.get("note")));
            case "block" -> phones.block(player, phone, act.get("number"), !act.get("on").equals("0"));
            case "forward" -> phones.forwardCalls(player, phone, act.get("to"), switch (act.get("mode")) {
                case "always" -> PhoneData.FORWARD_ALWAYS;
                case "fallback" -> PhoneData.FORWARD_FALLBACK;
                default -> PhoneData.FORWARD_OFF;
            });
            case "quiet" -> phones.doNotDisturb(player, phone, !act.get("on").equals("0"));
            case "store" -> apps.store(phone, app, act.get("key"), act.get("value"), act.get("add").equals("1"));
            case "delete" -> delete(phones, player, phone, apps, app, act);
            default -> throw new NetException("invalid", "that is not something a phone does");
        }
    }

    private static void delete(CellService phones, ServerPlayer player, UUID phone, WebApps apps, String app,
            PhoneTools.Act act) {
        if (act.params().containsKey("message")) phones.deleteMessage(player, phone, number(act.get("message")));
        else if (act.params().containsKey("thread")) phones.deleteConversation(player, phone, act.get("thread"));
        else if (act.params().containsKey("recent")) phones.deleteRecent(player, phone, number(act.get("recent")));
        else if (act.params().containsKey("contact")) phones.deleteContact(player, phone, number(act.get("contact")));
        else if (act.params().containsKey("store")) {
            apps.unstore(phone, app, act.get("store"), number(act.get("id")));
        }
    }

    private static int number(String text) {
        if (text.isEmpty()) return 0;
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new NetException("invalid", "not a number");
        }
    }
}
