package dev.trunkline.core.locker;

import dev.trunkline.core.json.Json;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/**
 * What a program may ask of a locker over the network, as JSON: {@code {"op":..., "slot":1..6, "code":...,
 * "on":...}} in, {@code {"ok":true,"result":...}} or {@code {"ok":false,"code":...,"message":...}} out. Things
 * cannot be moved this way.
 */
public final class LockerCommands {
    public static final int MAX_BODY = 512;
    /** A reply must fit a datagram; past this length each slot names only its first things. */
    private static final int MAX_REPLY = 6000;
    private static final int SHORT_ITEMS = 3;

    /** The locker being asked. */
    public interface Target {
        LockerBook book();

        /** The things in a slot, each as {@code {name, count}}. */
        List<Map<String, Object>> items(int slot);

        /** Whether somebody has the slot open, so that it only looks empty. */
        default boolean busy(int slot) {
            return false;
        }

        /** The book was changed: keep it. */
        void changed();
    }

    private LockerCommands() {
    }

    public static List<Map<String, Object>> slots(Target target) {
        var book = target.book();
        var out = new ArrayList<Map<String, Object>>();
        for (int slot = 0; slot < LockerBook.SLOTS; slot++) {
            var row = new LinkedHashMap<String, Object>();
            row.put("slot", slot + 1);
            row.put("used", book.used(slot));
            row.put("keep", book.keep(slot));
            row.put("items", target.items(slot));
            out.add(row);
        }
        return out;
    }

    private static List<Map<String, Object>> shortened(List<Map<String, Object>> rows) {
        for (var row : rows) {
            var items = (List<?>) row.get("items");
            if (items.size() > SHORT_ITEMS) {
                row.put("more", items.size() - SHORT_ITEMS);
                row.put("items", List.copyOf(items.subList(0, SHORT_ITEMS)));
            }
        }
        return rows;
    }

    private static int slot(Map<?, ?> call) {
        if (call.get("slot") instanceof Long n && n >= 1 && n <= LockerBook.SLOTS) return n.intValue() - 1;
        throw new LockerException("invalid", "a locker has slots 1 to " + LockerBook.SLOTS);
    }

    private static Object perform(Target target, Map<?, ?> call, RandomGenerator random) {
        var book = target.book();
        var op = String.valueOf(call.get("op"));
        switch (op) {
            case "slots" -> {
                return slots(target);
            }
            case "find" -> {
                int found = book.find(String.valueOf(call.get("code")));
                return found < 0 ? null : found + 1;
            }
            case "setCode" -> {
                var wanted = call.get("code");
                if (wanted != null && !(wanted instanceof String)) {
                    throw new LockerException("invalid", "a code is 4 digits, as text");
                }
                var code = book.setCode(slot(call), (String) wanted, random);
                target.changed();
                return code;
            }
            case "clearCode" -> {
                int slot = slot(call);
                if (target.busy(slot)) throw new LockerException("busy", "somebody has that slot open");
                book.clear(slot, target.items(slot).isEmpty());
                target.changed();
                return true;
            }
            case "keepCode" -> {
                if (!(call.get("on") instanceof Boolean on)) throw new LockerException("invalid", "true or false");
                book.keep(slot(call), on);
                target.changed();
                return true;
            }
            default -> throw new LockerException("invalid", "no such operation");
        }
    }

    public static String run(Target target, String body, RandomGenerator random) {
        var out = new LinkedHashMap<String, Object>();
        try {
            if (!(Json.parse(body, MAX_BODY) instanceof Map<?, ?> call)) {
                throw new LockerException("invalid", "not a request");
            }
            var result = perform(target, call, random);
            out.put("ok", true);
            if (result != null) out.put("result", result);
        } catch (LockerException e) {
            out.put("ok", false);
            out.put("code", e.code);
            out.put("message", e.getMessage());
        } catch (Json.JsonException e) {
            out.put("ok", false);
            out.put("code", "invalid");
            out.put("message", "not a request");
        }
        var text = Json.write(out);
        if (text.length() <= MAX_REPLY) return text;
        out.put("result", shortened(slots(target)));
        return Json.write(out);
    }
}
