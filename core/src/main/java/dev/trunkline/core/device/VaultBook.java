package dev.trunkline.core.device;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The bookkeeping of the device vault: which id is live where, which is parked, and with what generation. It holds
 * the rules of the internet contract, section 14, and knows nothing of Minecraft. {@code T} is what a parked
 * record keeps. Not thread safe: the server thread.
 *
 * <p>An id is in exactly one place, live at one position or parked here. A record which holds things ({@code
 * contents}) is never dropped by a limit or by age.
 */
public final class VaultBook<T> {
    /** How many records may be parked, together and for one owner, and how long a cleared one is kept. */
    public record Limits(int maxParked, int maxPerOwner, long keepClearedMillis) {
    }

    /**
     * One device. {@code pos} is where it is, if live, and where it last was, if parked. {@code owner} may be
     * null. {@code cleared} records wait for an operator; {@code since} is when it was parked or cleared, in
     * milliseconds. {@code data} is null for a device which was never parked; a claimed one keeps it until it is
     * parked again, so that a placement which is taken back does not lose it.
     */
    public record Entry<T>(UUID id, int gen, boolean live, String pos, String kind, UUID owner, String label,
            boolean contents, boolean cleared, long since, T data) {
    }

    /** The id a block is to carry. {@code copy}: it carried another device's id and is now a blank device. */
    public record Identity(UUID id, boolean copy) {
    }

    private Limits limits;
    private final Map<UUID, Entry<T>> entries = new LinkedHashMap<>();
    private final List<Entry<T>> erased = new ArrayList<>();

    public VaultBook(Limits limits) {
        this.limits = limits;
    }

    public void limits(Limits next) {
        limits = next;
    }

    public Entry<T> get(UUID id) {
        return entries.get(id);
    }

    /** Everything, live ones too: what is to be saved. */
    public Collection<Entry<T>> entries() {
        return List.copyOf(entries.values());
    }

    /** Puts back a saved entry. */
    public void restore(Entry<T> entry) {
        entries.put(entry.id(), entry);
    }

    /** The parked records, oldest first; of one owner, or of everybody for null. */
    public List<Entry<T>> parked(UUID owner) {
        return entries.values().stream()
                .filter(e -> !e.live() && (owner == null || owner.equals(e.owner())))
                .sorted(Comparator.<Entry<T>>comparingLong(Entry::since))
                .toList();
    }

    /**
     * The records which were dropped for good since the last call, by clearing, a limit or age: whatever else the
     * world holds for them may go now.
     */
    public List<Entry<T>> drainErased() {
        var out = List.copyOf(erased);
        erased.clear();
        return out;
    }

    // ---- ids ----

    /**
     * The id of the device standing at {@code pos}, which now carries {@code current} (null if it never had one).
     * A block and a parked record with the same id at the same position are left by a crash: the block wins. An id
     * which is live elsewhere ({@code stillThere} says so), or parked from another position, belongs to another
     * device, so this one is a copy and gets an id of its own.
     */
    public Identity identify(UUID current, String pos, String kind, UUID owner, Predicate<Entry<T>> stillThere) {
        var entry = current == null ? null : entries.get(current);
        if (current != null && entry != null) {
            boolean here = entry.pos().equals(pos);
            boolean taken = entry.live() ? !here && stillThere.test(entry) : !here;
            if (!taken) {
                entries.put(current, new Entry<>(current, entry.gen(), true, pos, kind, owner, "", false, false, 0,
                        entry.live() ? entry.data() : null));
                return new Identity(current, false);
            }
        } else if (current != null) {
            entries.put(current, live(current, 0, pos, kind, owner));
            return new Identity(current, false);
        }
        var id = UUID.randomUUID();
        entries.put(id, live(id, 0, pos, kind, owner));
        return new Identity(id, current != null);
    }

    private Entry<T> live(UUID id, int gen, String pos, String kind, UUID owner) {
        return new Entry<>(id, gen, true, pos, kind, owner, "", false, false, 0, null);
    }

    /** The generation which an item dropped now must carry to claim the record. */
    public int pointerGen(UUID id) {
        var entry = entries.get(id);
        if (entry == null) return 1;
        return entry.live() ? entry.gen() + 1 : entry.gen();
    }

    // ---- parking ----

    /** Whether {@link #park} would find room for one more record of this owner. */
    public boolean canPark(UUID owner) {
        return roomFor(owner, false);
    }

    /**
     * Takes a live device out of the world. False if it is not live at {@code pos}, or there is no room and no
     * cleared record which may go; the device is then unchanged.
     */
    public boolean park(UUID id, String pos, String kind, UUID owner, String label, boolean contents, T data,
            long now) {
        var entry = entries.get(id);
        if (entry == null || !entry.live() || !entry.pos().equals(pos) || !roomFor(owner, true)) return false;
        entries.put(id, new Entry<>(id, entry.gen() + 1, false, pos, kind, owner, label, contents, false, now, data));
        return true;
    }

    private boolean roomFor(UUID owner, boolean make) {
        var parked = parked(null);
        var mine = parked.stream().filter(e -> java.util.Objects.equals(owner, e.owner())).toList();
        var going = new ArrayList<Entry<T>>();
        if (owner != null && mine.size() >= limits.maxPerOwner()) {
            var spare = mine.stream().filter(VaultBook::disposable).limit(mine.size() - limits.maxPerOwner() + 1L)
                    .toList();
            if (spare.size() < mine.size() - limits.maxPerOwner() + 1) return false;
            going.addAll(spare);
        }
        int over = parked.size() - going.size() - limits.maxParked() + 1;
        if (over > 0) {
            var spare = parked.stream().filter(e -> disposable(e) && !going.contains(e)).limit(over).toList();
            if (spare.size() < over) return false;
            going.addAll(spare);
        }
        if (make) going.forEach(this::erase);
        return true;
    }

    private static boolean disposable(Entry<?> entry) {
        return entry.cleared() && !entry.contents();
    }

    private void erase(Entry<T> entry) {
        entries.remove(entry.id());
        erased.add(entry);
    }

    /** Forgets a device which is leaving the world with nothing to keep. */
    public void forget(UUID id) {
        var entry = entries.get(id);
        if (entry != null && entry.live()) entries.remove(id);
    }

    /**
     * Placing an item: the record, if it is parked, not cleared, of this generation and of this kind of block. It
     * is live at {@code pos} from now on and the returned entry is what it kept. Otherwise null: a blank device.
     * An item of the generation which is live can claim again only if the block it was placed as is not there
     * ({@code stillThere}): a protection mod took the placement back and gave the item back.
     */
    public Entry<T> claim(UUID id, int gen, String pos, String kind, Predicate<Entry<T>> stillThere) {
        var entry = entries.get(id);
        if (entry == null || entry.cleared() || entry.gen() != gen || !entry.kind().equals(kind)
                || entry.live() && (entry.data() == null || stillThere.test(entry))) {
            return null;
        }
        entries.put(id, new Entry<>(id, gen, true, pos, kind, entry.owner(), "", false, false, 0, entry.data()));
        return entry;
    }

    /**
     * A placement which was taken back after it had claimed the record (a protection mod cancelled it): the record
     * is parked again with the same generation and the same data, so the item handed back claims it. False if
     * there is no claimed record at {@code pos}.
     */
    public boolean unclaim(UUID id, String pos, String label, boolean contents, long now) {
        var entry = entries.get(id);
        if (entry == null || !entry.live() || entry.data() == null || !entry.pos().equals(pos)) return false;
        entries.put(id, new Entry<>(id, entry.gen(), false, pos, entry.kind(), entry.owner(), label, contents,
                false, now, entry.data()));
        return true;
    }

    /**
     * The newest parked record, not a cleared one, of a device of this owner and kind which was at {@code pos};
     * null if there is none. For a block which stands there without an id after a crash.
     */
    public Entry<T> parkedAt(String pos, String kind, UUID owner) {
        Entry<T> found = null;
        for (var entry : entries.values()) {
            if (!entry.live() && !entry.cleared() && entry.pos().equals(pos) && entry.kind().equals(kind)
                    && owner != null && owner.equals(entry.owner())
                    && (found == null || entry.since() >= found.since())) {
                found = entry;
            }
        }
        return found;
    }

    // ---- clearing and operators ----

    /**
     * Clears a parked record. Its owner erases it at once (unless it holds things); anybody else, or a machine
     * ({@code byOwner} false), leaves it for {@code keepClearedMillis}. Items which point at it are void either
     * way. False if there is no such parked record.
     */
    public boolean clear(UUID id, boolean byOwner, long now) {
        var entry = entries.get(id);
        if (entry == null || entry.live()) return false;
        if (entry.cleared() && !byOwner) return true;
        if (!entry.contents() && (byOwner || limits.keepClearedMillis() <= 0)) {
            erase(entry);
        } else {
            entries.put(id, new Entry<>(id, entry.gen() + 1, false, entry.pos(), entry.kind(), entry.owner(),
                    entry.label(), entry.contents(), true, now, entry.data()));
        }
        return true;
    }

    /**
     * Keeps what a device held before somebody other than its owner reset it in place, as a cleared record with an
     * id of its own. Null if nothing is kept (no room, or cleared records are not kept).
     */
    public UUID archive(UUID owner, String pos, String kind, String label, T data, long now) {
        if (limits.keepClearedMillis() <= 0 || !roomFor(owner, true)) return null;
        var id = UUID.randomUUID();
        entries.put(id, new Entry<>(id, 1, false, pos, kind, owner, label, false, true, now, data));
        return id;
    }

    /**
     * A record which is live although no block stands where it says (a crash) is parked, so that it can be given
     * again. The caller has looked. {@code nothing} stands in for a record which kept no data.
     */
    public void lost(UUID id, T nothing, boolean contents, long now) {
        var entry = entries.get(id);
        if (entry == null || !entry.live()) return;
        var data = entry.data() == null ? nothing : entry.data();
        entries.put(id, new Entry<>(id, entry.gen(), false, entry.pos(), entry.kind(), entry.owner(), entry.label(),
                contents, false, now, data));
    }

    /**
     * Replaces what a record keeps by the same without the things and stored documents, which are no longer the
     * record's to give back: they are in the block, or fell out. False if it keeps nothing.
     */
    public boolean strip(UUID id, T data) {
        var entry = entries.get(id);
        if (entry == null || entry.data() == null) return false;
        entries.put(id, new Entry<>(id, entry.gen(), entry.live(), entry.pos(), entry.kind(), entry.owner(),
                entry.label(), false, entry.cleared(), entry.since(), data));
        return true;
    }

    /**
     * A parked device whose block, settings and things were carried elsewhere whole ({@code /clone ... move}, a
     * mover): it is live at {@code pos} and keeps nothing here. Returns what it kept, or null if it is not a
     * parked record of this kind and owner; the caller knows that it was parked just now.
     */
    public Entry<T> moved(UUID id, String pos, String kind, UUID owner) {
        var entry = entries.get(id);
        if (entry == null || entry.live() || entry.cleared() || !entry.kind().equals(kind)
                || !java.util.Objects.equals(entry.owner(), owner)) {
            return null;
        }
        entries.put(id, live(id, entry.gen(), pos, kind, owner));
        return entry;
    }

    /** An operator makes the item again: a new generation, so that older items are void. Null if not parked. */
    public Entry<T> give(UUID id, long now) {
        var entry = entries.get(id);
        if (entry == null || entry.live()) return null;
        var next = new Entry<>(id, entry.gen() + 1, false, entry.pos(), entry.kind(), entry.owner(), entry.label(),
                entry.contents(), false, now, entry.data());
        entries.put(id, next);
        return next;
    }

    /** The things of a parked record were taken out; {@code data} is what is left. */
    public void emptied(UUID id, T data) {
        var entry = entries.get(id);
        if (entry == null || entry.live()) return;
        entries.put(id, new Entry<>(id, entry.gen(), false, entry.pos(), entry.kind(), entry.owner(), entry.label(),
                false, entry.cleared(), entry.since(), data));
    }

    /** Drops the cleared records whose time is over. */
    public void expire(long now) {
        for (var entry : List.copyOf(entries.values())) {
            if (!entry.live() && disposable(entry) && now - entry.since() >= limits.keepClearedMillis()) erase(entry);
        }
    }
}
