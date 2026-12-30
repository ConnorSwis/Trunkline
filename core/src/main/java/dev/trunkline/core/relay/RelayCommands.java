package dev.trunkline.core.relay;

import dev.trunkline.core.json.Json;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a program may ask of a relay over the network, as JSON: {@code {"op":"status"|"input"|"output"|"name",
 * "side":..., "power":0..15, "name":...}} in, {@code {"ok":true,"result":...}} or
 * {@code {"ok":false,"code":...,"message":...}} out. Sides are those of a computer, seen from the relay's front.
 */
public final class RelayCommands {
    public static final int MAX_BODY = 512;
    public static final int MAX_NAME = 32;
    public static final List<String> SIDES = List.of("top", "bottom", "front", "back", "left", "right");

    /** The relay being asked. Sides are always one of {@link #SIDES}. */
    public interface Target {
        /** The redstone power coming in on a side, 0 to 15. */
        int input(String side);

        /** The power the relay was told to give on a side, 0 to 15. */
        int output(String side);

        /** Gives this power, 0 to 15, on a side, and keeps it across restarts. */
        void output(String side, int power);

        String name();

        void name(String name);
    }

    private RelayCommands() {
    }

    private static String side(Object value) {
        if (value instanceof String side && SIDES.contains(side)) return side;
        throw new RelayException("invalid", "sides are top, bottom, front, back, left and right");
    }

    private static Object perform(Target target, Map<?, ?> call) {
        switch (String.valueOf(call.get("op"))) {
            case "status" -> {
                var inputs = new LinkedHashMap<String, Object>();
                var outputs = new LinkedHashMap<String, Object>();
                for (var side : SIDES) {
                    inputs.put(side, target.input(side));
                    outputs.put(side, target.output(side));
                }
                var out = new LinkedHashMap<String, Object>();
                out.put("name", target.name());
                out.put("inputs", inputs);
                out.put("outputs", outputs);
                return out;
            }
            case "input" -> {
                return target.input(side(call.get("side")));
            }
            case "output" -> {
                var side = side(call.get("side"));
                var power = call.get("power");
                if (power == null) return target.output(side);
                if (!(power instanceof Long n) || n < 0 || n > 15) {
                    throw new RelayException("invalid", "a power is a whole number from 0 to 15");
                }
                target.output(side, n.intValue());
                return n;
            }
            case "name" -> {
                var wanted = call.get("name");
                if (wanted != null) {
                    if (!(wanted instanceof String name) || name.length() > MAX_NAME
                            || name.chars().anyMatch(Character::isISOControl)) {
                        throw new RelayException("invalid", "a name is up to " + MAX_NAME + " characters");
                    }
                    target.name(name);
                }
                return target.name();
            }
            default -> throw new RelayException("invalid", "no such operation");
        }
    }

    public static String run(Target target, String body) {
        var out = new LinkedHashMap<String, Object>();
        try {
            if (!(Json.parse(body, MAX_BODY) instanceof Map<?, ?> call)) {
                throw new RelayException("invalid", "not a request");
            }
            var result = perform(target, call);
            out.put("ok", true);
            out.put("result", result);
        } catch (RelayException e) {
            out.put("ok", false);
            out.put("code", e.code);
            out.put("message", e.getMessage());
        } catch (Json.JsonException e) {
            out.put("ok", false);
            out.put("code", "invalid");
            out.put("message", "not a request");
        }
        return Json.write(out);
    }
}
