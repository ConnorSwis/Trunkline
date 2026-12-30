package dev.trunkline.mod.cell.web;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.json.Json;
import java.util.List;
import java.util.Map;

/**
 * A web app manifest ({@code /.well-known/trunkline-app.json}) and the checks on text from untrusted sites. The
 * permissions are {@code calls}, {@code texts}, {@code contacts} and {@code notices} (or {@code notify}); others are
 * reported as unsupported and never granted.
 *
 * <p>Owner: webapps.
 */
record Manifest(String name, String version, String icon, String start, boolean wantsNotify, boolean unsupported,
        int asks) {
    static final String PATH = "/.well-known/trunkline-app.json";
    static final int MAX_BYTES = 2048;
    static final int MAX_ICON_BYTES = 512;
    static final int MAX_ICON_SIDE = 16;
    static final int MAX_NAME = 24;
    static final int MAX_VERSION = 16;
    static final int MAX_PATH = 128;

    /** {@code icon} is the path of the picture, or "". Throws {@code invalid} for anything not allowed. */
    static Manifest parse(byte[] body) {
        if (body == null || body.length > MAX_BYTES) throw invalid("the manifest is too large");
        Object value;
        try {
            value = Json.parse(body, MAX_BYTES);
        } catch (Json.JsonException | NumberFormatException e) {
            throw invalid("the manifest is not JSON");
        }
        if (!(value instanceof Map<?, ?> map) || !(map.get("manifest") instanceof Number number)
                || number.longValue() != 1) {
            throw invalid("this is not a web app this phone understands");
        }
        var name = text(map.get("name"), 1, MAX_NAME);
        if (name == null) throw invalid("the app needs a name of at most " + MAX_NAME + " characters");
        var version = map.get("version") == null ? "" : text(map.get("version"), 0, MAX_VERSION);
        if (version == null) throw invalid("bad version");
        var icon = map.get("icon") == null ? "" : path(map.get("icon"));
        var start = map.get("start") == null ? "/" : path(map.get("start"));
        if (icon == null || start == null) throw invalid("the app's paths must stay on its own site");
        boolean notify = false;
        boolean unsupported = false;
        int asks = 0;
        var permissions = map.get("permissions");
        // An empty Lua table may arrive as an empty object.
        if (permissions instanceof List<?> list) {
            for (var entry : list) {
                int bit = entry instanceof String text ? PhoneTools.bit(text) : 0;
                if ("notify".equals(entry) || "notices".equals(entry)) notify = true;
                else if (bit != 0) asks |= bit;
                else unsupported = true;
            }
        } else if (permissions != null && !(permissions instanceof Map<?, ?> empty && empty.isEmpty())) {
            throw invalid("bad permissions");
        }
        return new Manifest(name, version, icon, start, notify, unsupported, asks);
    }

    private static NetException invalid(String message) {
        return new NetException("invalid", message);
    }

    /** One clean line of {@code min} to {@code max} characters, or null. An absent value is not clean. */
    static String text(Object value, int min, int max) {
        if (!(value instanceof String given) || given.length() > 4 * max) return null;
        var out = given.replaceAll("(?s)\u00A7.?|\\p{Cntrl}", "").strip();
        if (!out.equals(given.strip())) return null;
        int length = out.codePointCount(0, out.length());
        return length < min || length > max ? null : out;
    }

    /** A path on the same site, starting with one "/", or null. */
    static String path(Object value) {
        if (!(value instanceof String path) || path.isEmpty() || path.length() > MAX_PATH || path.charAt(0) != '/'
                || path.startsWith("//") || path.indexOf('\\') >= 0
                || !path.chars().allMatch(c -> c > 0x20 && c < 0x7F)) {
            return null;
        }
        return path;
    }

    /** The nfp icon, or "" if it is not a picture of at most 16 by 16 and 512 bytes. */
    static String icon(byte[] body) {
        if (body == null || body.length == 0 || body.length > MAX_ICON_BYTES) return "";
        var source = new String(body, java.nio.charset.StandardCharsets.UTF_8);
        var picture = Pictures.parse("nfp", source);
        if (picture == null || picture.width() > MAX_ICON_SIDE || picture.height() > MAX_ICON_SIDE) return "";
        return source;
    }
}
