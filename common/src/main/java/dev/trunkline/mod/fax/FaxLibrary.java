package dev.trunkline.mod.fax;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.Stats;
import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.fax.FaxInbox;
import dev.trunkline.core.fax.Faxes;
import dev.trunkline.core.fax.ReceivedFax;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.mod.TrunklineConfig;
import dev.trunkline.mod.TrunklineMod;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.LongSupplier;
import net.minecraft.nbt.CompoundTag;

/**
 * Sending, receiving and the lists of every fax number of a world, for fax machines and (with
 * {@link #key(UUID)}) cellphones. Server thread only.
 *
 * <p>A cellphone uses it like this: {@code engine.faxes().attach(host, library.inbox(key, 20))},
 * {@link #send}, {@link #find} for the lists, {@link #listen} for what arrives.
 *
 * <p>Each book is one file, written only when that book changes. A fax which arrives, and one handed over for
 * sending, is on disk before it is acknowledged; other changes are written shortly afterwards.
 */
public final class FaxLibrary {
    private static final int FORMAT = 2;

    /** Told after a book has changed because of the network: a fax arrived, or one sent was answered. */
    @FunctionalInterface
    public interface Listener {
        void changed(String key, boolean arrived);
    }

    /** What a loaded fax machine wants to hear about its own book. */
    interface Watcher {
        /** Anything in the book changed. */
        void changed();

        default void arrived(FaxBook.Received fax) {
        }

        default void answered(FaxBook.Sent fax) {
        }
    }

    private final Map<String, FaxBook> books = new LinkedHashMap<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, Watcher> watchers = new HashMap<>();
    private final Map<String, ArrayDeque<Long>> sends = new HashMap<>();
    /** Files which exist and cannot be used; their books are neither served nor overwritten. */
    private final Set<String> unreadable = new HashSet<>();
    /** Books set aside which are not on disk under their new key yet, by that key: the key they had. */
    private final Map<String, String> aside = new LinkedHashMap<>();
    private final FaxShelf shelf;
    private final TrunklineConfig.Fax limits;
    private LongSupplier clock = System::currentTimeMillis;
    private long arrivalSecond;
    private int arrivals;
    private String closedCode;
    private String closedReason;

    FaxLibrary(FaxShelf shelf, TrunklineConfig.Fax limits) {
        this.shelf = shelf;
        this.limits = limits;
    }

    public static String key(NodePos pos) {
        return "block " + pos;
    }

    public static String key(UUID phone) {
        return "phone " + phone;
    }

    /** The file name of a book. */
    static String name(String key) {
        return Crypto.toHex(Crypto.sha256(key.getBytes(StandardCharsets.UTF_8))).substring(0, 32);
    }

    static CompoundTag file(String key, FaxBook book) {
        var tag = new CompoundTag();
        tag.putInt("format", FORMAT);
        tag.putString("key", key);
        tag.put("book", book.save());
        return tag;
    }

    void clock(LongSupplier millis) {
        clock = millis;
    }

    /** Reads every stored book. */
    void load() {
        for (var name : shelf.names()) {
            if (!name.matches("[0-9a-f]{32}")) continue;
            try {
                var tag = shelf.load(name);
                if (tag == null) continue;
                var key = tag.getString("key");
                if (tag.getInt("format") > FORMAT || !name(key).equals(name)) {
                    unreadable.add(name);
                    TrunklineMod.LOG.error("Trunkline: the fax file {} is not one this version can use", name);
                    continue;
                }
                books.put(key, FaxBook.load(tag.getCompound("book")));
            } catch (RuntimeException e) {
                unreadable.add(name);
                TrunklineMod.LOG.error("Trunkline: the fax file {} cannot be read and is left alone", name, e);
            }
        }
    }

    /** Nothing is taken or written from now on. */
    void close(String code, String reason) {
        closedCode = code;
        closedReason = reason;
    }

    public void listen(Listener listener) {
        listeners.add(listener);
    }

    public void unlisten(Listener listener) {
        listeners.remove(listener);
    }

    void watch(String key, Watcher watcher) {
        watchers.put(key, watcher);
    }

    void unwatch(String key, Watcher watcher) {
        watchers.remove(key, watcher);
    }

    /** Null if nothing has been kept under this key. */
    public FaxBook find(String key) {
        return books.get(key);
    }

    /** The book under this key, made on first use. */
    public FaxBook book(String key, int capacity) {
        if (closedCode != null) throw new NetException(closedCode, closedReason);
        var book = books.get(key);
        if (book == null) {
            // Its old file is not to be written over before the faxes in it are on disk elsewhere.
            finishAside();
            if (aside.containsValue(key)) throw new NetException("storage_full", "earlier faxes cannot be saved yet");
            if (unreadable.contains(name(key))) throw new NetException("review", "its stored faxes cannot be read");
            if (books.size() >= limits.maxBooks) throw new NetException("full", "too many fax machines in this world");
            books.put(key, book = new FaxBook(capacity));
            // A machine keeps its file, so that it listens again after a restart. A phone's empty book is not kept.
            if (key.startsWith("block ")) write(key);
        }
        return book;
    }

    public List<String> keys() {
        return new ArrayList<>(books.keySet());
    }

    /** Writes one book to disk now; false if that failed. */
    private boolean write(String key) {
        var book = books.get(key);
        return closedCode == null && book != null && shelf.writeNow(name(key), () -> file(key, book));
    }

    /** After a book was changed by hand: have it written and tell whoever watches it. */
    void changed(String key) {
        var book = books.get(key);
        if (book == null || closedCode != null) return;
        shelf.markDirty(name(key), () -> file(key, book));
        var watcher = watchers.get(key);
        if (watcher != null) watcher.changed();
    }

    /** What the device vault keeps of a book, or null if there is nothing in it which would be missed. */
    CompoundTag export(String key) {
        var book = books.get(key);
        return book == null || book.isBlank() ? null : book.save();
    }

    /**
     * Puts an exported book under a key, over what is there, and writes it. False if books cannot be kept: the
     * library is closed or the file of that key cannot be used; in the second case they are kept under a key of
     * their own, since the device vault forgets its copy.
     */
    boolean restore(String key, CompoundTag saved) {
        if (closedCode != null) return false;
        finishAside();
        if (unreadable.contains(name(key)) || aside.containsValue(key)) {
            var kept = keptKey(key);
            books.put(kept, FaxBook.load(saved));
            // Its own key as the old one: it is only written again until it is on disk, and nothing is deleted.
            aside.put(kept, kept);
            logKept(key, kept);
            finishAside();
            return false;
        }
        books.put(key, FaxBook.load(saved));
        write(key);
        changed(key);
        return true;
    }

    /**
     * A book whose machine is gone and cannot be kept by the device vault: it moves to a key of its own, which no
     * machine uses, and stays there for an operator. The old file is deleted only once the new one is on disk. A
     * blank book is left, to be removed with its machine.
     */
    public void setAside(String key) {
        var book = books.get(key);
        if (book == null || book.isBlank() || closedCode != null) return;
        var kept = keptKey(key);
        books.remove(key);
        sends.remove(key);
        books.put(kept, book);
        aside.put(kept, key);
        logKept(key, kept);
        finishAside();
    }

    private static String keptKey(String key) {
        return "kept " + key + " " + UUID.randomUUID();
    }

    private static void logKept(String key, String kept) {
        TrunklineMod.LOG.error("Trunkline: the faxes of \"{}\" are kept in data/trunkline/fax/{}.dat for an operator",
                key, name(kept));
    }

    /** Writes books which were set aside and are not on disk under their new key yet. */
    void finishAside() {
        if (aside.isEmpty()) return;
        for (var each : List.copyOf(aside.entrySet())) {
            if (!write(each.getKey())) continue;
            aside.remove(each.getKey());
            if (!books.containsKey(each.getValue())) shelf.delete(name(each.getValue()));
        }
    }

    public void remove(String key) {
        sends.remove(key);
        if (books.remove(key) != null && closedCode == null) shelf.delete(name(key));
    }

    private long bookBytes() {
        return limits.bookTextKiB * 1024L;
    }

    private long totalBytes() {
        long total = 0;
        for (var book : books.values()) total += book.size();
        return total;
    }

    private void tell(String key, boolean arrived) {
        for (var listener : listeners) listener.changed(key, arrived);
    }

    private static String refused(String code) {
        Stats.shared().count("fax.refused." + code, 1);
        return code;
    }

    /** Whether the world may take another arrival this second. */
    private boolean arrivalAllowed() {
        long second = clock.getAsLong() / 1000;
        if (second != arrivalSecond) {
            arrivalSecond = second;
            arrivals = 0;
        }
        return arrivals < limits.arrivalsPerSecondWorld;
    }

    /** Stores what arrives under {@code key}; a fax counts as taken only once it is on disk. */
    public FaxInbox inbox(String key, int capacity) {
        book(key, capacity);
        return new FaxInbox() {
            @Override
            public String admit(String from, boolean verified) {
                var book = books.get(key);
                if (closedCode != null) return refused(closedCode);
                if (book == null) return "no_fax";
                var refusal = book.refusal(from, verified, bookBytes());
                if (refusal == null && totalBytes() >= limits.worldTextKiB * 1024L) refusal = "full";
                if (refusal == null && !shelf.admitsNew()) refusal = "storage_full";
                if (refusal == null && !arrivalAllowed()) refusal = "busy";
                if (refusal != null) return refused(refusal);
                arrivals++;
                return null;
            }

            @Override
            public String stored(String from, String id) {
                var book = books.get(key);
                return book == null ? null : book.stored(from, id);
            }

            @Override
            public boolean store(ReceivedFax fax) {
                return take(key, fax);
            }
        };
    }

    private boolean take(String key, ReceivedFax fax) {
        var book = books.get(key);
        if (book == null || closedCode != null || !shelf.admitsNew()) return false;
        long after = book.bytesAfterAdding(FaxBook.bytesOf(fax.document()), bookBytes());
        if (after < 0 || totalBytes() - book.size() + after > limits.worldTextKiB * 1024L) return false;
        var before = book.snapshot();
        var kept = book.add(fax.id(), fax.from(), fax.document(), fax.receivedAt(), fax.verified(), bookBytes());
        if (kept == null) return false;
        if (!write(key)) {
            book.revert(before);
            return false;
        }
        var watcher = watchers.get(key);
        if (watcher != null) {
            watcher.changed();
            watcher.arrived(kept);
        }
        tell(key, true);
        return true;
    }

    private void allowSend(String key) {
        long now = clock.getAsLong();
        var times = sends.computeIfAbsent(key, k -> new ArrayDeque<>());
        while (!times.isEmpty() && now - times.peek() >= 60_000) times.poll();
        if (times.size() >= limits.sendPerMinute) {
            throw new NetException("rate_limited", "too many faxes sent; wait a minute");
        }
        times.add(now);
    }

    /** Sends from the telephone {@code hostId}, and keeps the entry and its outcome in the sent list. */
    public void send(Faxes faxes, String key, int capacity, int hostId, String to, FaxDocument document) {
        send(faxes, key, capacity, hostId, to, document, "");
    }

    /**
     * As above, under a reference of the caller's: a second call with the same one returns the first one's id and
     * sends nothing. Returns the fax id.
     */
    String send(Faxes faxes, String key, int capacity, int hostId, String to, FaxDocument document, String ref) {
        var book = book(key, capacity);
        if (!ref.isEmpty()) {
            var known = book.ref(ref);
            if (known != null) return known.id();
        }
        allowSend(key);
        var id = UUID.randomUUID().toString();
        var entry = new FaxBook.Sent(id, to, document.title(), document.pages().size(), clock.getAsLong(), "sending",
                ref, document.hash(), "");
        book.addSent(entry);
        if (!ref.isEmpty()) book.addRef(new FaxBook.Ref(ref, id, "sending"));
        // On disk before anything leaves: after a crash it shows as interrupted and is never sent twice.
        if (!write(key)) {
            book.removeSent(id);
            book.removeRef(ref);
            throw new NetException("storage_full", "the fax could not be saved");
        }
        try {
            faxes.send(hostId, id, to, document, entry.at(), result -> {
                book.sentState(id, result.ok() ? result.receipt() ? "receipt" : "delivered" : result.error(),
                        result.token(), bookBytes());
                changed(key);
                var watcher = watchers.get(key);
                var done = book.sent().stream().filter(s -> s.id().equals(id)).findFirst().orElse(null);
                if (watcher != null && done != null) watcher.answered(done);
                tell(key, false);
            });
        } catch (NetException e) {
            book.sentState(id, e.code, null, bookBytes());
            book.removeRef(ref);
            changed(key);
            throw e;
        }
        return id;
    }

    List<Stats.Gauge> gauges() {
        long sending = books.values().stream().flatMap(b -> b.sent().stream())
                .filter(s -> s.state().equals("sending")).count();
        return List.of(new Stats.Gauge("books", books.size(), limits.maxBooks, "count"),
                new Stats.Gauge("textBytes", totalBytes(), limits.worldTextKiB * 1024L, "bytes"),
                new Stats.Gauge("sending", sending, 0, "count"),
                new Stats.Gauge("unreadable", unreadable.size(), 0, "files"));
    }
}
