package dev.trunkline.mod.cell.web;

import dev.trunkline.core.phone.PhoneNames;
import dev.trunkline.core.secure.SiteCert;
import dev.trunkline.mod.cell.PhoneData;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * A link which opens a page of the phone instead of one of the web. Nothing here acts: the phone's own screen opens filled in and the person sends.
 * {@code first} is the number, app host or request id; {@code second} the body, name or "then"
 * path.
 */
public record PhoneLink(Kind kind, String first, String second) {
    public enum Kind {
        TEL, SMS, CONTACT, INSTALL, CONFIRM
    }

    /** Installing and confirming count only on a page whose address was proven. */
    public boolean secureOnly() {
        return kind == Kind.INSTALL || kind == Kind.CONFIRM;
    }

    /** Whether this is a link of one of these schemes, well formed or not: such a link never leads to the web. */
    public static boolean phoneScheme(String href) {
        return href != null && href.strip().matches("(?is)(tel|sms|mailto|trunkline):.*");
    }

    /** Null if it is not one of these links, or if anything about it is not allowed. */
    public static PhoneLink parse(String href) {
        if (href == null || href.length() > WebUrl.MAX_LENGTH) return null;
        var link = href.strip();
        int colon = link.indexOf(':');
        if (colon < 0) return null;
        var scheme = link.substring(0, colon);
        var rest = link.substring(colon + 1);
        int mark = rest.indexOf('?');
        var head = mark < 0 ? rest : rest.substring(0, mark);
        var query = query(mark < 0 ? "" : rest.substring(mark + 1));
        if (query == null) return null;
        return switch (scheme) {
            case "tel" -> mark < 0 ? number(Kind.TEL, head, "") : null;
            case "sms" -> number(Kind.SMS, head, capBytes(query.getOrDefault("body", ""), 500));
            case "trunkline" -> switch (head) {
                case "contact" -> {
                    var number = query.getOrDefault("number", "");
                    var name = cap(query.getOrDefault("name", ""), PhoneData.MAX_NAME);
                    yield number.isEmpty() && name.isEmpty() || !number.isEmpty() && !isNumber(number) ? null
                            : new PhoneLink(Kind.CONTACT, number, name);
                }
                case "confirm" -> {
                    var id = query.getOrDefault("id", "");
                    yield rest.equals("confirm?id=" + id) && id.matches("[0-9a-f]{32}")
                            ? new PhoneLink(Kind.CONFIRM, id, "") : null;
                }
                case "install" -> {
                    var app = query.getOrDefault("app", "");
                    var then = query.getOrDefault("then", "");
                    if (mark >= 0 && !isAppHost(app) || !then.isEmpty() && Manifest.path(then) == null) yield null;
                    yield new PhoneLink(Kind.INSTALL, app, then);
                }
                default -> null;
            };
            default -> null;
        };
    }

    /** A domain name, not an address. */
    public static boolean isAppHost(String host) {
        return host != null && host.length() <= 253 && host.equals(host.toLowerCase(java.util.Locale.ROOT))
                && !host.startsWith("*") && !host.matches("[0-9.]+") && SiteCert.isSiteName(host);
    }

    private static boolean isNumber(String text) {
        return !text.startsWith("ip:") && PhoneNames.parse(text) != null;
    }

    private static PhoneLink number(Kind kind, String head, String body) {
        var number = decode(head);
        return number != null && isNumber(number) ? new PhoneLink(kind, number, body) : null;
    }

    /** Null if any part is badly encoded or holds a character which is refused. */
    static Map<String, String> query(String text) {
        var out = new HashMap<String, String>();
        for (var part : text.split("&")) {
            if (part.isEmpty()) continue;
            int equals = part.indexOf('=');
            var value = decode(equals < 0 ? "" : part.substring(equals + 1));
            if (value == null) return null;
            out.putIfAbsent(equals < 0 ? part : part.substring(0, equals), value);
        }
        return out;
    }

    static String decode(String text) {
        var bytes = new ByteArrayOutputStream();
        var raw = text.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < raw.length; i++) {
            if (raw[i] != '%') {
                bytes.write(raw[i]);
                continue;
            }
            if (i + 2 >= raw.length) return null;
            int high = Character.digit(raw[i + 1], 16);
            int low = Character.digit(raw[i + 2], 16);
            if (high < 0 || low < 0) return null;
            bytes.write(high * 16 + low);
            i += 2;
        }
        try {
            var out = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            return out.codePoints().anyMatch(c -> Character.isISOControl(c) || c == '\u00A7'
                    || Character.getType(c) == Character.FORMAT) ? null : out;
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /** A text message is measured in bytes. */
    private static String capBytes(String text, int max) {
        var out = cap(text, max);
        while (out.getBytes(StandardCharsets.UTF_8).length > max) {
            out = out.substring(0, out.offsetByCodePoints(out.length(), -1));
        }
        return out;
    }

    private static String cap(String text, int max) {
        return text.length() <= max ? text
                : text.substring(0, Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max);
    }
}
