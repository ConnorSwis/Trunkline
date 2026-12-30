package dev.trunkline.core.phone;

import dev.trunkline.core.json.Json;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The signalling messages of docs/protocols/basics.md, strictly validated. */
final class PhoneWire {
    static final int MAX_BYTES = 8192;
    static final int MAX_TARGETS = 8;
    private static final Set<String> METHODS = Set.of("INVITE", "TRYING", "RINGING", "OK", "ACK", "BYE", "CANCEL",
            "BUSY", "DECLINE", "REDIRECT", "REGISTER", "CHALLENGE", "ERROR", "KEEPALIVE", "SIGNUP", "MESSAGE", "UPDATE", "REFER", "REFERRED", "QUEUED", "MENU", "DIGIT",
            "FAX", "RECEIPT");

    record Message(String method, String call, long seq, Map<?, ?> fields) {
        /** A printable ASCII string field of at most {@code max} characters, or null. */
        String text(String key, int max) {
            return printable(fields.get(key), max);
        }

        /** The text of a message: 1..{@code maxBytes} bytes of UTF-8 without control characters but newline. */
        String body(String key, int maxBytes) {
            return fields.get(key) instanceof String s && isBody(s, maxBytes) ? s : null;
        }

        long number(String key, long fallback) {
            var given = fields.get(key);
            if (given instanceof Long value) return value;
            // A large whole number written with an exponent, as CC computers may write a time.
            return given instanceof Double value && value == Math.rint(value) && Math.abs(value) < 1e15
                    ? value.longValue() : fallback;
        }

        /** A boolean field, or null. */
        Boolean flag(String key) {
            return fields.get(key) instanceof Boolean value ? value : null;
        }

        /** A list field, or null. */
        List<?> list(String key) {
            return fields.get(key) instanceof List<?> value ? value : null;
        }

        List<String> targets() {
            var out = new ArrayList<String>();
            if (fields.get("targets") instanceof List<?> list) {
                for (var element : list) {
                    var target = printable(element, 128);
                    if (target != null) out.add(target);
                    if (out.size() == MAX_TARGETS) break;
                }
            }
            return out;
        }
    }

    private PhoneWire() {
    }

    static String printable(Object value, int max) {
        if (!(value instanceof String s) || s.length() > max) return null;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < 0x20 || s.charAt(i) > 0x7e) return null;
        }
        return s;
    }

    static boolean isBody(String text, int maxBytes) {
        if (text == null || text.isEmpty() || text.length() > maxBytes
                || text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > maxBytes) {
            return false;
        }
        return text.codePoints().allMatch(c -> c == '\n'
                || !Character.isISOControl(c) && (c < 0xD800 || c > 0xDFFF));
    }

    /** Null for anything malformed. */
    static Message parse(byte[] data) {
        Object value;
        try {
            value = Json.parse(data, MAX_BYTES);
        } catch (Json.JsonException | NumberFormatException e) {
            return null;
        }
        if (!(value instanceof Map<?, ?> map) || !Long.valueOf(1).equals(map.get("v"))) return null;
        var method = printable(map.get("m"), 16);
        var call = printable(map.get("call"), 36);
        if (method == null || !METHODS.contains(method) || call == null || !call.matches("[0-9a-f-]{8,36}")) return null;
        if (!(map.get("seq") instanceof Long seq) || seq < 0 || seq > Integer.MAX_VALUE) return null;
        return new Message(method, call, seq, map);
    }

    /** {@code extra} is alternating keys and values; null values are left out. */
    static byte[] encode(String method, String call, long seq, Object... extra) {
        var out = new LinkedHashMap<String, Object>();
        out.put("v", 1L);
        out.put("m", method);
        out.put("call", call);
        out.put("seq", seq);
        for (int i = 0; i + 1 < extra.length; i += 2) {
            if (extra[i + 1] != null) out.put((String) extra[i], extra[i + 1]);
        }
        return Json.writeBytes(out);
    }
}
