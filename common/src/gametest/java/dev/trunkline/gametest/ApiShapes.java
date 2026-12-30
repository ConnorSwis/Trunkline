package dev.trunkline.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * What computers got from peripherals and events, compared with the API reference (api.json): a field which is not
 * documented, a value of another type, a field which is not optional and missing, and a class, field or function
 * the reference has and the recording does not.
 */
final class ApiShapes {
    private final Map<String, JsonObject> classes = new LinkedHashMap<>();
    private final Map<String, JsonObject> aliases = new LinkedHashMap<>();
    private final Set<String> peripherals = new TreeSet<>();
    private final Set<String> silentEvents = new TreeSet<>();

    /** Every fault once. */
    private final Set<String> faults = new LinkedHashSet<>();
    /** Class to the names of the fields seen in any instance of it. */
    private final Map<String, Set<String>> seen = new TreeMap<>();
    /** The instance of each class with the most fields: what an Example can be made from. */
    private final Map<String, JsonObject> fullest = new TreeMap<>();
    private final Set<String> called = new TreeSet<>();

    ApiShapes() {
        var in = ApiShapes.class.getResourceAsStream("/trunkline-api/api.json");
        if (in == null) throw new IllegalStateException("api.json is not among the test resources");
        try (var reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            var api = JsonParser.parseReader(reader).getAsJsonObject();
            for (var element : api.getAsJsonArray("entries")) {
                var entry = element.getAsJsonObject();
                var kind = entry.get("kind").getAsString();
                // Of the globals only the SIM drive belongs here; `trunkline` is the network API (ApiReferenceTest).
                var named = entry.get("name").getAsString();
                if (kind.equals("peripheral") || named.equals("trunkline_sim")) peripherals.add(named);
                for (var one : entry.getAsJsonArray("classes")) {
                    classes.put(one.getAsJsonObject().get("name").getAsString(), one.getAsJsonObject());
                }
                for (var one : entry.getAsJsonArray("aliases")) {
                    aliases.put(one.getAsJsonObject().get("name").getAsString(), one.getAsJsonObject());
                }
            }
            for (var list : api.getAsJsonObject("notCovered").entrySet()) {
                var events = list.getValue().getAsJsonObject().getAsJsonArray("event");
                if (events != null) events.forEach(name -> silentEvents.add(name.getAsString()));
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, JsonObject> members(String className, String list) {
        var out = new LinkedHashMap<String, JsonObject>();
        var cls = classes.get(className);
        for (var parent : cls.getAsJsonArray("parents")) out.putAll(members(parent.getAsString(), list));
        for (var member : cls.getAsJsonArray(list)) {
            var object = member.getAsJsonObject();
            if (list.equals("fields") && object.get("private").getAsBoolean()) continue;
            out.put(object.get("name").getAsString(), object);
        }
        return out;
    }

    /** One record.json of one computer: {@code {calls = {{type, name, value?, code?}}, events = {{name, args}}}}. */
    void add(String recording) {
        var record = JsonParser.parseString(recording).getAsJsonObject();
        for (var element : list(record, "calls")) call(element.getAsJsonObject());
        for (var element : list(record, "events")) event(element.getAsJsonObject());
    }

    /** An empty Lua table is written as {@code {}}. */
    private static JsonArray list(JsonObject record, String name) {
        var value = record.get(name);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    private void call(JsonObject call) {
        var type = call.get("type").getAsString();
        var name = call.get("name").getAsString();
        var at = type + "." + name;
        var function = classes.containsKey(type) ? members(type, "functions").get(name) : null;
        if (function == null) {
            faults.add(at + " is called and not documented");
            return;
        }
        called.add(at);
        if (call.has("code")) {
            var code = call.get("code").getAsString();
            var fails = function.getAsJsonArray("fails");
            if (!fails.contains(new com.google.gson.JsonPrimitive(code))) {
                faults.add(at + " failed with '" + code + "', which its Fails line does not list");
            }
            return;
        }
        var returns = function.getAsJsonArray("returns");
        var value = call.get("value");
        if (returns.isEmpty()) {
            if (value != null) faults.add(at + " returns " + value + " and documents no return value");
            return;
        }
        var why = check(value, returns.get(0).getAsJsonObject().get("type").getAsString(), at);
        if (why != null) faults.add(why);
    }

    private void event(JsonObject event) {
        var name = event.get("name").getAsString();
        if (!classes.containsKey("event." + name)) {
            if (!silentEvents.contains(name)) faults.add("event " + name + " is queued and not documented");
            return;
        }
        var args = event.getAsJsonObject("args");
        var table = new JsonObject();
        int at = 0;
        for (var field : members("event." + name, "fields").keySet()) {
            var value = args.get(Integer.toString(++at));
            if (value != null) table.add(field, value);
        }
        for (var key : args.keySet()) {
            if (Integer.parseInt(key) > at) faults.add("event " + name + " has an argument " + key + " beyond " + at);
        }
        var why = check(table, "event." + name, name);
        if (why != null) faults.add(why);
    }

    /** Cuts a type at its top level. */
    private static List<String> cut(String text, char separator) {
        var out = new ArrayList<String>();
        int depth = 0, start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '<' || c == '(' || c == '{') depth++;
            else if (c == '>' || c == ')' || c == '}') depth--;
            else if (c == separator && depth == 0) {
                out.add(text.substring(start, i).strip());
                start = i + 1;
            }
        }
        out.add(text.substring(start).strip());
        return out;
    }

    private static boolean is(JsonElement value, String kind) {
        if (!value.isJsonPrimitive()) return false;
        var primitive = value.getAsJsonPrimitive();
        return switch (kind) {
            case "string" -> primitive.isString();
            case "boolean" -> primitive.isBoolean();
            case "number" -> primitive.isNumber();
            default -> primitive.isNumber() && primitive.getAsDouble() == Math.rint(primitive.getAsDouble());
        };
    }

    /** Why the value is not of the type, or null. */
    private String check(JsonElement value, String kind, String at) {
        if (kind.endsWith("?")) {
            if (value == null) return null;
            kind = kind.substring(0, kind.length() - 1);
        }
        var choices = cut(kind, '|');
        if (choices.size() > 1) {
            if (value == null && choices.contains("nil")) return null;
            for (var choice : choices) {
                if (check(value, choice, at) == null) return null;
            }
            return at + " is " + value + ", none of " + kind;
        }
        if (value == null) return kind.equals("nil") || kind.equals("any") ? null : at + " is missing";
        if (kind.endsWith("[]")) {
            // An empty Lua table is written as an object.
            if (value.isJsonObject() && value.getAsJsonObject().isEmpty()) return null;
            if (!value.isJsonArray()) return at + " is no list: " + value;
            var inner = kind.substring(0, kind.length() - 2);
            String first = null;
            for (var one : value.getAsJsonArray()) {
                var why = check(one, inner, at + "[]");
                if (first == null) first = why;
            }
            return first;
        }
        switch (kind) {
            case "any" -> {
                return null;
            }
            case "string", "boolean", "number", "integer" -> {
                return is(value, kind) ? null : at + " is " + value + ", not " + kind;
            }
            case "true", "false" -> {
                return is(value, "boolean") && value.getAsString().equals(kind) ? null : at + " is not " + kind;
            }
            case "table" -> {
                return value.isJsonObject() || value.isJsonArray() ? null : at + " is no table";
            }
            default -> {
            }
        }
        if (kind.startsWith("\"")) {
            return is(value, "string") && kind.equals('"' + value.getAsString() + '"') ? null : at + " is not " + kind;
        }
        if (kind.startsWith("table<")) {
            if (!value.isJsonObject()) return at + " is no table with names";
            var inner = cut(kind.substring(6, kind.length() - 1), ',').get(1);
            for (var entry : value.getAsJsonObject().entrySet()) {
                var why = check(entry.getValue(), inner, at + "." + entry.getKey());
                if (why != null) return why;
            }
            return null;
        }
        var alias = aliases.get(kind);
        if (alias != null) {
            var values = alias.getAsJsonArray("values");
            if (values.isEmpty()) return check(value, alias.get("type").getAsString(), at);
            for (var one : values) {
                if (is(value, "string") && one.getAsJsonObject().get("value").getAsString().equals(value.getAsString())) {
                    return null;
                }
            }
            return at + " is " + value + ", not one of " + kind;
        }
        if (!classes.containsKey(kind)) return at + ": no type " + kind;
        if (!value.isJsonObject()) return at + " is no table: " + value;
        return object(value.getAsJsonObject(), kind, at);
    }

    private String object(JsonObject value, String kind, String at) {
        var fields = members(kind, "fields");
        var names = seen.computeIfAbsent(kind, key -> new TreeSet<>());
        names.addAll(value.keySet());
        var old = fullest.get(kind);
        if (old == null || value.size() > old.size()) fullest.put(kind, value);
        for (var key : value.keySet()) {
            if (!fields.containsKey(key)) faults.add(at + ": " + kind + " has no field '" + key + "' (value "
                    + value.get(key) + ")");
        }
        for (var field : fields.values()) {
            var name = field.get("name").getAsString();
            var type = field.get("type").getAsString() + (field.get("optional").getAsBoolean() ? "?" : "");
            var why = check(value.get(name), type, at + ": " + kind + "." + name);
            if (why != null) faults.add(why);
        }
        return null;
    }

    /** The classes a value of this type may hold. */
    private void reach(String type, Set<String> into) {
        for (var name : type.split("[^A-Za-z0-9_.]+")) {
            if (classes.containsKey(name) && into.add(name)) {
                members(name, "fields").values().forEach(field -> reach(field.get("type").getAsString(), into));
            }
        }
    }

    /** The faults of the recording, with what of the reference it never showed. */
    List<String> faults() {
        var out = new ArrayList<>(faults);
        var expected = new LinkedHashSet<String>();
        for (var type : peripherals) {
            for (var function : members(type, "functions").values()) {
                var name = function.get("name").getAsString();
                if (!called.contains(type + "." + name)) out.add(type + "." + name + " was never called");
                for (var result : function.getAsJsonArray("returns")) {
                    reach(result.getAsJsonObject().get("type").getAsString(), expected);
                }
            }
        }
        for (var name : classes.keySet()) {
            if (name.startsWith("event.")) reach(name, expected);
        }
        for (var name : expected) {
            if (!seen.containsKey(name)) out.add(name + " was never seen");
        }
        return out;
    }

    /** Optional fields which no instance had: nothing here has compared them. */
    List<String> unseenOptional() {
        var out = new ArrayList<String>();
        seen.forEach((name, names) -> members(name, "fields").keySet().stream().filter(f -> !names.contains(f))
                .forEach(field -> out.add(name + "." + field)));
        return out;
    }

    Map<String, JsonObject> fullest() {
        return fullest;
    }
}
