package dev.trunkline.mod.cell.web;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The rules of the phone's tools for apps: which links and forms are phone actions,
 * what permission each needs, and what a placeholder is.
 */
public final class PhoneTools {
    public static final int CALLS = 1;
    public static final int TEXTS = 2;
    public static final int CONTACTS = 4;
    public static final int ALL = CALLS | TEXTS | CONTACTS;

    /** {@code {name}} as a list or a screen argument fills it in. */
    public static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z][A-Za-z0-9_]{0,23})\\}");
    private static final Pattern ACTION = Pattern.compile(
            "(?s)(tel:[^?]*|sms:[^?]*(\\?.*)?|trunkline:(contact|block|forward|quiet|store|delete)(\\?.*)?)");

    /** One phone action: {@code verb} and its parameters, those of a form's fields included. */
    public record Act(String verb, Map<String, String> params) {
        public String get(String name) {
            return params.getOrDefault(name, "");
        }

        /** The permission it needs, or 0 for none. */
        public int needs() {
            return switch (verb) {
                case "tel", "block", "forward", "quiet" -> CALLS;
                case "sms" -> TEXTS;
                case "contact" -> CONTACTS;
                case "delete" -> params.containsKey("message") || params.containsKey("thread") ? TEXTS
                        : params.containsKey("recent") ? CALLS : params.containsKey("contact") ? CONTACTS : 0;
                default -> 0;
            };
        }
    }

    private PhoneTools() {
    }

    public static boolean holds(String text) {
        return text != null && PLACEHOLDER.matcher(text).find();
    }

    /** Whether a link or a form's action is one of the phone's tools; only these may carry what the phone fills in. */
    public static boolean isAction(String href) {
        return href != null && href.length() <= WebUrl.MAX_LENGTH && ACTION.matcher(href.strip()).matches()
                && href.chars().noneMatch(Character::isISOControl);
    }

    /**
     * The action of a link or form as filled in, with the form's {@code fields} (which win over the query), or null
     * if it is none. The number of {@code tel:} and {@code sms:} is the parameter "number".
     */
    public static Act act(String link, Map<String, String> fields) {
        if (!isAction(link)) return null;
        var text = link.strip();
        int colon = text.indexOf(':');
        var scheme = text.substring(0, colon);
        var rest = text.substring(colon + 1);
        int mark = rest.indexOf('?');
        var head = mark < 0 ? rest : rest.substring(0, mark);
        var params = new LinkedHashMap<String, String>();
        var query = mark < 0 ? Map.<String, String>of() : PhoneLink.query(rest.substring(mark + 1));
        if (query == null) return null;
        params.putAll(query);
        var verb = scheme.equals("trunkline") ? head : scheme;
        if (!scheme.equals("trunkline") && !head.isEmpty()) {
            var number = PhoneLink.decode(head);
            if (number == null) return null;
            params.put("number", number);
        }
        fields.forEach((name, value) -> {
            // The number written in the link itself stands; a form's "to" is a number too.
            if (value == null) return;
            var key = (verb.equals("tel") || verb.equals("sms")) && name.equals("to") ? "number" : name;
            params.put(key, value);
        });
        return new Act(verb, params);
    }

    /** Percent-encoded, so that a filled-in value can add nothing to a link. */
    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** The permissions by name, as a manifest asks for them. */
    static final List<String> NAMES = List.of("calls", "texts", "contacts");

    static int bit(String name) {
        int at = NAMES.indexOf(name);
        return at < 0 ? 0 : 1 << at;
    }
}
