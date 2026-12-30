package dev.trunkline.mod.cell;

import dev.trunkline.core.persist.Tree;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/**
 * The networks one phone remembers, with their passwords, which stay on the server. A network is known by its
 * name and owner. Not thread safe (server thread).
 */
public final class KnownNetworks {
    public static final int MAX = 32;

    /**
     * {@code kind} is "" for a network which was handed to the phone and not seen yet: its owner is not known yet.
     * {@code changed}: the saved password stopped working.
     */
    public record Entry(int id, String ssid, String kind, String owner, String key, boolean auto, boolean changed,
            long used) {
        boolean unbound() {
            return kind.isEmpty();
        }

        boolean matches(String name, String who) {
            return ssid.equals(name) && (unbound() || owner.equals(who));
        }

        @Override
        public String toString() {
            return "Entry[id=" + id + ", ssid=" + ssid + ", kind=" + kind + "]";
        }
    }

    /**
     * How one network in range stands for this phone. {@code entry} is what is known about it, or null;
     * {@code key} is what to join it with; {@code broken}: the saved password has just turned out wrong.
     */
    record Verdict(NetworkChooser.Candidate candidate, Entry entry, String key, boolean broken) {
    }

    private final List<Entry> entries = new ArrayList<>();
    private boolean openNetworks = true;
    private int nextId = 1;
    private long clock;

    /** The longest unused first is the last. */
    public List<Entry> entries() {
        return entries.stream().sorted(Comparator.comparingLong(Entry::used).reversed()).toList();
    }

    public Entry entry(int id) {
        return entries.stream().filter(e -> e.id() == id).findFirst().orElse(null);
    }

    public boolean openNetworks() {
        return openNetworks;
    }

    void openNetworks(boolean on) {
        openNetworks = on;
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    /** The entry for a network of this name and owner; one of the same kind comes first. */
    Entry find(String ssid, String kind, String owner) {
        return entries.stream().filter(e -> e.matches(ssid, owner))
                .min(Comparator.comparingInt(e -> e.kind().equals(kind) ? 0 : 1)).orElse(null);
    }

    /** Saves a network which has just been joined with {@code key}. */
    Entry remember(String ssid, String kind, String owner, String key) {
        var old = entries.stream()
                .filter(e -> e.matches(ssid, owner) && (e.unbound() || e.kind().equals(kind))).findFirst().orElse(null);
        var next = new Entry(old == null ? nextId++ : old.id(), ssid, kind, owner, key, old == null || old.auto(),
                false, ++clock);
        if (old != null) entries.remove(old);
        add(next);
        return next;
    }

    private void add(Entry entry) {
        entries.add(entry);
        while (entries.size() > MAX) {
            entries.remove(entries.stream().min(Comparator.comparingLong(Entry::used)).orElseThrow());
        }
    }

    private void replace(Entry next) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).id() == next.id()) entries.set(i, next);
        }
    }

    /** It is in use now; one not seen before learns its kind and owner. */
    void used(Entry e, String kind, String owner) {
        replace(new Entry(e.id(), e.ssid(), e.unbound() ? kind : e.kind(), e.unbound() ? owner : e.owner(), e.key(),
                e.auto(), e.changed(), ++clock));
    }

    void changed(Entry e) {
        replace(new Entry(e.id(), e.ssid(), e.kind(), e.owner(), e.key(), e.auto(), true, e.used()));
    }

    void auto(int id, boolean on) {
        var e = entry(id);
        if (e != null) replace(new Entry(id, e.ssid(), e.kind(), e.owner(), e.key(), on, e.changed(), e.used()));
    }

    /** Returns what was forgotten, for {@link #restore}, or null. */
    Entry forget(int id) {
        var e = entry(id);
        if (e != null) entries.remove(e);
        return e;
    }

    void restore(Entry e) {
        if (entry(e.id()) == null && entries.stream()
                .noneMatch(o -> o.ssid().equals(e.ssid()) && o.kind().equals(e.kind()) && o.owner().equals(e.owner()))) {
            add(e);
        }
    }

    /**
     * {@code access} answers for a key: "ok", "wrong_key" or anything else for not usable. {@code locked} means
     * the network needs a key.
     */
    Verdict judge(NetworkChooser.Id id, boolean locked, int signal, Function<String, String> access) {
        var entry = find(id.ssid(), id.kind(), id.owner());
        if (entry != null) {
            var key = locked ? entry.key() : "";
            var answer = entry.changed() ? "wrong_key" : access.apply(key);
            // Only the very network the password was saved for can show that it has changed.
            boolean broken = !entry.changed() && answer.equals("wrong_key") && entry.kind().equals(id.kind());
            boolean usable = answer.equals("ok");
            return new Verdict(new NetworkChooser.Candidate(id, id.wifi() ? 0 : 1, usable, entry.auto(), signal),
                    entry, key, broken);
        }
        boolean usable = !locked && access.apply("").equals("ok");
        // A known name under another owner is never joined without being asked.
        boolean namesake = entries.stream().anyMatch(e -> e.ssid().equals(id.ssid()));
        return new Verdict(new NetworkChooser.Candidate(id, id.wifi() ? 2 : 3, usable, openNetworks && !namesake,
                signal), null, "", false);
    }

    // ---- persistence ----

    Tree save() {
        var tree = new Tree().put("open", openNetworks ? 1 : 0).put("next", nextId).put("clock", clock);
        tree.put("list", entries.stream().map(e -> new Tree().put("id", e.id()).put("ssid", e.ssid())
                .put("kind", e.kind()).put("owner", e.owner()).put("key", e.key()).put("auto", e.auto() ? 1 : 0)
                .put("changed", e.changed() ? 1 : 0).put("used", e.used())).toList());
        return tree;
    }

    static KnownNetworks load(Tree tree) {
        var out = new KnownNetworks();
        out.openNetworks = tree.getLong("open") != 0;
        out.nextId = tree.getInt("next");
        out.clock = tree.getLong("clock");
        for (var t : tree.getTrees("list")) {
            out.add(new Entry(t.getInt("id"), t.getString("ssid"), t.getString("kind"), t.getString("owner"),
                    t.getString("key"), t.getLong("auto") != 0, t.getLong("changed") != 0, t.getLong("used")));
        }
        return out;
    }
}
