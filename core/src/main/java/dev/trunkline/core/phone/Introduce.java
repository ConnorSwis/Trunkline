package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.json.Json;
import java.util.Map;

/**
 * The exchange's word to a phone's router about who is going to call that phone:
 * {@code {"v":1,"m":"INTRODUCE","call":..,"seq":..,"caller":"ip:a.b.c.d:port"}}. Telephones do not know the method
 * and ignore it.
 */
public record Introduce(Ip4 caller, int port) {
    private static final int MAX_BYTES = 256;

    /** Null for anything else than a well formed message. */
    public static Introduce parse(byte[] data) {
        // Every signalling message is small text; only those which name the method are parsed.
        if (data.length > MAX_BYTES) return null;
        Object value;
        try {
            value = Json.parse(data, MAX_BYTES);
        } catch (Json.JsonException | NumberFormatException e) {
            return null;
        }
        if (!(value instanceof Map<?, ?> map) || !Long.valueOf(1).equals(map.get("v"))
                || !"INTRODUCE".equals(map.get("m")) || !(map.get("caller") instanceof String caller)
                || !caller.startsWith("ip:")) {
            return null;
        }
        int colon = caller.lastIndexOf(':');
        if (colon <= 3) return null;
        try {
            int port = Integer.parseInt(caller.substring(colon + 1));
            return port < 1 || port > 65535 ? null : new Introduce(Ip4.parse(caller.substring(3, colon)), port);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
