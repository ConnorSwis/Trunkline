package dev.trunkline.core.security;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.persist.Tree;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Which computers may program a device, as its owner approved: {@code lines}, {@code routes}, {@code settings}.
 * A computer without any right has no entry. Also the requests still waiting for an answer. Called under the
 * engine lock.
 */
public final class ComputerRights {
    public static final String LINES = "lines";
    public static final String ROUTES = "routes";
    public static final String SETTINGS = "settings";
    public static final Set<String> ALL = Set.of(LINES, ROUTES, SETTINGS);
    public static final int MAX_ENTRIES = 32;
    public static final int MAX_REQUESTS = 8;
    public static final int MAX_LABEL = 64;

    /** A computer with its rights, or what it asks for. */
    public record Entry(int computer, String label, Set<String> rights) {
    }

    private static final class Device {
        final Map<Integer, Entry> entries = new LinkedHashMap<>();
        /** Oldest first. */
        final LinkedHashMap<Integer, Entry> requests = new LinkedHashMap<>();

        boolean empty() {
            return entries.isEmpty() && requests.isEmpty();
        }
    }

    private final Map<DeviceId, Device> devices = new TreeMap<>();

    /** The rights of a computer on a device; empty if it has no entry. */
    public Set<String> of(DeviceId device, int computer) {
        var d = devices.get(device);
        var entry = d == null ? null : d.entries.get(computer);
        return entry == null ? Set.of() : entry.rights();
    }

    /** Gives a computer exactly these rights (none removes it), and settles its request. */
    public void set(DeviceId device, int computer, Set<String> rights) {
        var wanted = check(rights);
        var d = devices.get(device);
        var old = d == null ? null : d.entries.get(computer);
        var asked = d == null ? null : d.requests.get(computer);
        if (!wanted.isEmpty() && old == null && d != null && d.entries.size() >= MAX_ENTRIES) {
            throw new NetException("limit", "at most " + MAX_ENTRIES + " computers on one device");
        }
        if (wanted.isEmpty() && d == null) return;
        if (d == null) devices.put(device, d = new Device());
        d.requests.remove(computer);
        if (wanted.isEmpty()) d.entries.remove(computer);
        else {
            var label = asked != null ? asked.label() : old != null ? old.label() : "";
            d.entries.put(computer, new Entry(computer, label, wanted));
        }
        if (d.empty()) devices.remove(device);
    }

    /** Asks the owner. A newer request of a computer replaces its older one; asking for what it has does nothing. */
    public void request(DeviceId device, int computer, String label, Set<String> rights) {
        var wanted = check(rights);
        if (wanted.isEmpty()) throw new NetException("invalid", "ask for lines, routes or settings");
        var text = label == null ? "" : label;
        if (text.length() > MAX_LABEL || text.chars().anyMatch(c -> c < 32 || c == 127)) {
            throw new NetException("invalid", "a label is up to " + MAX_LABEL + " characters");
        }
        if (of(device, computer).containsAll(wanted)) return;
        var d = devices.computeIfAbsent(device, k -> new Device());
        d.requests.remove(computer);
        d.requests.put(computer, new Entry(computer, text, wanted));
        while (d.requests.size() > MAX_REQUESTS) d.requests.remove(d.requests.keySet().iterator().next());
    }

    /** The requests waiting on a device. */
    public List<Entry> requests(DeviceId device) {
        var d = devices.get(device);
        return d == null ? List.of() : List.copyOf(d.requests.values());
    }

    /** The computers with rights on a device. */
    public List<Entry> entries(DeviceId device) {
        var d = devices.get(device);
        return d == null ? List.of() : List.copyOf(d.entries.values());
    }

    /** Removes a computer's entry and request: also how a request is refused. */
    public void clear(DeviceId device, int computer) {
        var d = devices.get(device);
        if (d == null) return;
        d.entries.remove(computer);
        d.requests.remove(computer);
        if (d.empty()) devices.remove(device);
    }

    /** Removes everything about a device. */
    public void clear(DeviceId device) {
        devices.remove(device);
    }

    public boolean holds(DeviceId device) {
        return devices.containsKey(device);
    }

    public Tree save() {
        var list = new ArrayList<Tree>();
        devices.keySet().forEach(id -> list.add(save(id).put("device", id.toString())));
        return new Tree().put("devices", list);
    }

    public void load(Tree tree) {
        devices.clear();
        if (!tree.has("devices")) return;
        for (var t : tree.getTrees("devices")) load(DeviceId.parse(t.getString("device")), t);
    }

    public Tree save(DeviceId device) {
        var d = devices.get(device);
        if (d == null) return new Tree();
        return new Tree().put("entries", trees(d.entries.values())).put("requests", trees(d.requests.values()));
    }

    public void load(DeviceId device, Tree tree) {
        var d = new Device();
        read(tree, "entries", d.entries, MAX_ENTRIES);
        read(tree, "requests", d.requests, MAX_REQUESTS);
        if (d.empty()) devices.remove(device);
        else devices.put(device, d);
    }

    private static List<Tree> trees(Iterable<Entry> entries) {
        var out = new ArrayList<Tree>();
        for (var e : entries) {
            out.add(new Tree().put("computer", e.computer()).put("label", e.label())
                    .put("rights", List.copyOf(new TreeSet<>(e.rights()))));
        }
        return out;
    }

    private static void read(Tree tree, String key, Map<Integer, Entry> into, int max) {
        if (!tree.has(key)) return;
        for (var t : tree.getTrees(key)) {
            if (into.size() >= max) return;
            var rights = new TreeSet<>(t.getStrings("rights"));
            rights.retainAll(ALL);
            if (rights.isEmpty()) continue;
            into.put(t.getInt("computer"),
                    new Entry(t.getInt("computer"), t.has("label") ? t.getString("label") : "", Set.copyOf(rights)));
        }
    }

    private static Set<String> check(Set<String> rights) {
        if (rights == null) return Set.of();
        for (var right : rights) {
            if (right == null || !ALL.contains(right)) {
                throw new NetException("invalid", "the rights are lines, routes and settings");
            }
        }
        return Set.copyOf(rights);
    }
}
