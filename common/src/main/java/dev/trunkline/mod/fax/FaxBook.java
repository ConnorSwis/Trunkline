package dev.trunkline.mod.fax;

import dev.trunkline.core.fax.FaxDocument;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/**
 * What one fax number keeps (a machine, or a cellphone): every list is bounded. The page text and the receipt
 * tokens count towards a byte limit.
 *
 * <p>A fax is removed to make room only if it is finished with: printed, or, once a program may receive from the
 * machine, acknowledged by the program as well (and printed, unless automatic printing is off).
 */
public final class FaxBook {
    public static final int MAX_SENT = 20;
    public static final int MAX_CONTACTS = 32;
    public static final int MAX_BLOCKED = 32;
    /** Program references remembered beyond the sent list, so that a retry never sends twice. */
    public static final int MAX_REFS = 64;

    /**
     * A fax which arrived. {@code seq} names it within this book. {@code acked}: a program has taken note of it.
     * {@code queued}: a program asked for it to be printed.
     */
    public record Received(int seq, String id, String from, FaxDocument document, long at, boolean verified,
            boolean printed, boolean acked, boolean queued) {
        public String key() {
            return from + " " + id;
        }

        long bytes() {
            return bytesOf(document);
        }
    }

    /**
     * {@code state}: "sending", "delivered" (no signed receipt), "receipt", or why it failed. {@code ref} is the
     * sending program's own name for it or "", {@code receiptToken} the signed receipt or "".
     */
    public record Sent(String id, String to, String title, int pages, long at, String state, String ref, String hash,
            String receiptToken) {
    }

    /** A program reference and what became of the fax sent under it. */
    public record Ref(String ref, String id, String state) {
    }

    public record Contact(String name, String number) {
    }

    private final int capacity;
    private final List<Received> received = new ArrayList<>();
    private final List<Sent> sent = new ArrayList<>();
    private final List<Ref> refs = new ArrayList<>();
    private final List<Contact> contacts = new ArrayList<>();
    private final List<String> blocked = new ArrayList<>();
    private boolean knownOnly;
    private boolean autoPrint = true;
    /** A computer has the right to receive from this machine. */
    private boolean programOwned;
    private int nextSeq = 1;
    private long bytes;

    FaxBook(int capacity) {
        this.capacity = capacity;
    }

    static long bytesOf(FaxDocument document) {
        return document.pages().stream().mapToLong(p -> p.getBytes(StandardCharsets.UTF_8).length).sum();
    }

    public int capacity() {
        return capacity;
    }

    /** Oldest first. */
    public List<Received> received() {
        return List.copyOf(received);
    }

    /** Newest first. */
    public List<Sent> sent() {
        return List.copyOf(sent);
    }

    public List<Contact> contacts() {
        return List.copyOf(contacts);
    }

    public List<String> blocked() {
        return List.copyOf(blocked);
    }

    public boolean knownOnly() {
        return knownOnly;
    }

    void knownOnly(boolean value) {
        knownOnly = value;
    }

    public boolean autoPrint() {
        return autoPrint;
    }

    void autoPrint(boolean value) {
        autoPrint = value;
    }

    public boolean programOwned() {
        return programOwned;
    }

    void programOwned(boolean value) {
        programOwned = value;
    }

    public Received find(int seq) {
        return received.stream().filter(f -> f.seq() == seq).findFirst().orElse(null);
    }

    String stored(String from, String id) {
        return received.stream().filter(f -> f.from().equals(from) && f.id().equals(id))
                .map(f -> f.document().hash()).findFirst().orElse(null);
    }

    /** Why a fax from this sender is not taken, or null. */
    String refusal(String from, boolean verified, long maxBytes) {
        var number = from.split("@")[0];
        if (blocked.stream().anyMatch(b -> b.equals(from) || b.equals(number))) return "blocked";
        if (knownOnly && !verified && contacts.stream().noneMatch(c -> c.number().equals(from)
                || c.number().equals(number))) {
            return "blocked";
        }
        return makingRoom(1, maxBytes) == null ? "full" : null;
    }

    private boolean evictable(Received fax) {
        if (fax.queued()) return false;
        if (programOwned) return fax.acked() && (fax.printed() || !autoPrint);
        return fax.printed();
    }

    /** Whether nothing can be removed to make room for another fax. */
    boolean full() {
        return received.size() >= capacity && received.stream().noneMatch(this::evictable);
    }

    /**
     * The finished faxes, oldest first, which would have to go so that {@code added} bytes of one more fit; null
     * if even all of them would not be enough.
     */
    private List<Received> makingRoom(long added, long maxBytes) {
        int count = received.size();
        long size = bytes;
        var out = new ArrayList<Received>();
        for (var fax : received) {
            if (count < capacity && size + added <= maxBytes) break;
            if (!evictable(fax)) continue;
            out.add(fax);
            count--;
            size -= fax.bytes();
        }
        return count < capacity && size + added <= maxBytes ? out : null;
    }

    /** What the book would hold after {@link #add} of so many bytes, or -1 if it would be refused. */
    long bytesAfterAdding(long added, long maxBytes) {
        var gone = makingRoom(added, maxBytes);
        return gone == null ? -1 : bytes - gone.stream().mapToLong(Received::bytes).sum() + added;
    }

    Received add(String id, String from, FaxDocument document, long at, boolean verified) {
        return add(id, from, document, at, verified, Long.MAX_VALUE);
    }

    /** Adds a fax; the oldest finished ones make room. Null, with nothing removed, if there is none. */
    Received add(String id, String from, FaxDocument document, long at, boolean verified, long maxBytes) {
        long added = bytesOf(document);
        var gone = makingRoom(added, maxBytes);
        if (gone == null) return null;
        for (var fax : gone) delete(fax.seq());
        var fax = new Received(nextSeq++, id, from, document, at, verified, false, false, false);
        received.add(fax);
        bytes += added;
        return fax;
    }

    /** The received faxes as they are now, to {@link #revert} an add which could not be written. */
    List<Received> snapshot() {
        return List.copyOf(received);
    }

    void revert(List<Received> before) {
        for (var fax : List.copyOf(received)) delete(fax.seq());
        for (var fax : before) {
            received.add(fax);
            bytes += fax.bytes();
        }
    }

    boolean delete(int seq) {
        var fax = find(seq);
        if (fax == null) return false;
        received.remove(fax);
        bytes -= fax.bytes();
        return true;
    }

    private boolean change(int seq, Predicate<Received> needed, java.util.function.UnaryOperator<Received> with) {
        for (int i = 0; i < received.size(); i++) {
            var fax = received.get(i);
            if (fax.seq() != seq) continue;
            if (!needed.test(fax)) return false;
            received.set(i, with.apply(fax));
            return true;
        }
        return false;
    }

    /** Every page has come out; returns whether that changed anything. */
    boolean markPrinted(int seq) {
        return change(seq, f -> !f.printed() || f.queued(), f -> new Received(f.seq(), f.id(), f.from(),
                f.document(), f.at(), f.verified(), true, f.acked(), false));
    }

    boolean ack(int seq) {
        return change(seq, f -> !f.acked(), f -> new Received(f.seq(), f.id(), f.from(), f.document(), f.at(),
                f.verified(), f.printed(), true, f.queued()));
    }

    boolean queue(int seq) {
        return change(seq, f -> !f.queued(), f -> new Received(f.seq(), f.id(), f.from(), f.document(), f.at(),
                f.verified(), f.printed(), f.acked(), true));
    }

    void addSent(Sent fax) {
        sent.addFirst(fax);
        while (sent.size() > MAX_SENT) bytes -= sent.removeLast().receiptToken().length();
        bytes += fax.receiptToken().length();
    }

    void removeSent(String id) {
        sent.removeIf(s -> {
            if (!s.id().equals(id)) return false;
            bytes -= s.receiptToken().length();
            return true;
        });
    }

    /**
     * How a fax ended. The receipt token is kept only while the book has room for it: the state still says
     * "receipt" otherwise.
     */
    void sentState(String id, String state, String token, long maxBytes) {
        for (int i = 0; i < sent.size(); i++) {
            var s = sent.get(i);
            if (!s.id().equals(id)) continue;
            var kept = token != null && bytes + token.length() <= maxBytes ? token : s.receiptToken();
            bytes += kept.length() - s.receiptToken().length();
            sent.set(i, new Sent(s.id(), s.to(), s.title(), s.pages(), s.at(), state, s.ref(), s.hash(), kept));
        }
        refs.replaceAll(r -> !r.id().equals(id) ? r : new Ref(r.ref(), id, state));
    }

    /** The sent fax or remembered reference of this id or reference, or null. */
    Ref ref(String ref) {
        return refs.stream().filter(r -> r.ref().equals(ref)).findFirst().orElse(null);
    }

    void addRef(Ref ref) {
        refs.removeIf(r -> r.ref().equals(ref.ref()));
        refs.add(ref);
        while (refs.size() > MAX_REFS) refs.removeFirst();
    }

    void removeRef(String ref) {
        refs.removeIf(r -> r.ref().equals(ref));
    }

    boolean saveContact(String name, String number) {
        boolean known = contacts.stream().anyMatch(c -> c.name().equals(name));
        if (!known && contacts.size() >= MAX_CONTACTS) return false;
        contacts.removeIf(c -> c.name().equals(name));
        contacts.add(new Contact(name, number));
        return true;
    }

    void deleteContact(String name) {
        contacts.removeIf(c -> c.name().equals(name));
    }

    boolean block(String number) {
        if (blocked.contains(number)) return true;
        if (blocked.size() >= MAX_BLOCKED) return false;
        blocked.add(number);
        return true;
    }

    void unblock(String number) {
        blocked.remove(number);
    }

    /** Bytes of page text and receipt tokens kept. */
    long size() {
        return bytes;
    }

    /** No fax, contact, blocked number or changed setting; what the rights of computers imply does not count. */
    boolean isBlank() {
        return received.isEmpty() && sent.isEmpty() && refs.isEmpty() && contacts.isEmpty() && blocked.isEmpty()
                && !knownOnly && autoPrint;
    }

    /** Whether there is nothing here which would be missed. */
    boolean isEmpty() {
        return received.isEmpty() && sent.isEmpty() && refs.isEmpty() && contacts.isEmpty() && blocked.isEmpty()
                && !knownOnly && autoPrint && !programOwned && nextSeq == 1;
    }

    CompoundTag save() {
        var tag = new CompoundTag();
        tag.putInt("capacity", capacity);
        tag.putInt("next", nextSeq);
        tag.putBoolean("knownOnly", knownOnly);
        tag.putBoolean("autoPrint", autoPrint);
        tag.putBoolean("programOwned", programOwned);
        var faxes = new ListTag();
        for (var fax : received) {
            var entry = new CompoundTag();
            entry.putInt("seq", fax.seq());
            entry.putString("id", fax.id());
            entry.putString("from", fax.from());
            entry.putString("title", fax.document().title());
            var pages = new ListTag();
            fax.document().pages().forEach(p -> pages.add(StringTag.valueOf(p)));
            entry.put("pages", pages);
            entry.putLong("at", fax.at());
            entry.putBoolean("verified", fax.verified());
            entry.putBoolean("printed", fax.printed());
            entry.putBoolean("acked", fax.acked());
            entry.putBoolean("queued", fax.queued());
            faxes.add(entry);
        }
        tag.put("received", faxes);
        var out = new ListTag();
        for (var fax : sent) {
            var entry = new CompoundTag();
            entry.putString("id", fax.id());
            entry.putString("to", fax.to());
            entry.putString("title", fax.title());
            entry.putInt("pages", fax.pages());
            entry.putLong("at", fax.at());
            entry.putString("state", fax.state());
            entry.putString("ref", fax.ref());
            entry.putString("hash", fax.hash());
            entry.putString("receiptToken", fax.receiptToken());
            out.add(entry);
        }
        tag.put("sent", out);
        var named = new ListTag();
        for (var ref : refs) {
            var entry = new CompoundTag();
            entry.putString("ref", ref.ref());
            entry.putString("id", ref.id());
            entry.putString("state", ref.state());
            named.add(entry);
        }
        tag.put("refs", named);
        var people = new ListTag();
        for (var contact : contacts) {
            var entry = new CompoundTag();
            entry.putString("name", contact.name());
            entry.putString("number", contact.number());
            people.add(entry);
        }
        tag.put("contacts", people);
        var numbers = new ListTag();
        blocked.forEach(n -> numbers.add(StringTag.valueOf(n)));
        tag.put("blocked", numbers);
        return tag;
    }

    /** A book as {@link #save} wrote it. */
    static FaxBook load(CompoundTag tag) {
        var book = new FaxBook(Math.clamp(tag.getInt("capacity"), 1, 64));
        book.nextSeq = Math.max(1, tag.getInt("next"));
        book.knownOnly = tag.getBoolean("knownOnly");
        book.autoPrint = tag.getBoolean("autoPrint");
        book.programOwned = tag.getBoolean("programOwned");
        for (var element : tag.getList("received", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) element;
            var pages = entry.getList("pages", Tag.TAG_STRING).stream().map(Tag::getAsString).toList();
            var document = new FaxDocument(entry.getString("title"), pages);
            if (!document.valid() || book.received.size() >= book.capacity) continue;
            var fax = new Received(entry.getInt("seq"), entry.getString("id"), entry.getString("from"), document,
                    entry.getLong("at"), entry.getBoolean("verified"), entry.getBoolean("printed"),
                    entry.getBoolean("acked"), entry.getBoolean("queued"));
            book.received.add(fax);
            book.bytes += fax.bytes();
            book.nextSeq = Math.max(book.nextSeq, fax.seq() + 1);
        }
        for (var element : tag.getList("sent", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) element;
            if (book.sent.size() >= MAX_SENT) break;
            // Whatever was on its way when the server stopped is over.
            var state = interrupted(entry.getString("state"));
            var fax = new Sent(entry.getString("id"), entry.getString("to"), entry.getString("title"),
                    entry.getInt("pages"), entry.getLong("at"), state, entry.getString("ref"),
                    entry.getString("hash"), entry.getString("receiptToken"));
            book.sent.add(fax);
            book.bytes += fax.receiptToken().length();
        }
        for (var element : tag.getList("refs", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) element;
            book.addRef(new Ref(entry.getString("ref"), entry.getString("id"),
                    interrupted(entry.getString("state"))));
        }
        for (var element : tag.getList("contacts", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) element;
            book.saveContact(entry.getString("name"), entry.getString("number"));
        }
        for (var element : tag.getList("blocked", Tag.TAG_STRING)) book.block(element.getAsString());
        return book;
    }

    private static String interrupted(String state) {
        return state.equals("sending") ? "interrupted" : state;
    }
}
