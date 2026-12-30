package dev.trunkline.mod.fax;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.phone.PhoneNames;
import dev.trunkline.mod.net.NetworkService;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a program may do with a fax machine (docs/LUA_API.md). The peripheral has checked the computer's
 * rights before it calls here. Text goes to Lua as UTF-8. Server thread only.
 */
public final class FaxPrograms {
    private static final int LIST = 20;

    private final NetworkService service;
    private final NodePos node;
    private final FaxBlockEntity fax;
    private final FaxLibrary library;
    private final String key;

    public FaxPrograms(NetworkService service, NodePos node, FaxBlockEntity fax) {
        this.service = service;
        this.node = node;
        this.fax = fax;
        this.library = service.faxes().library();
        this.key = FaxLibrary.key(node);
    }

    private FaxBook found() {
        return library.find(key);
    }

    private FaxBook book() {
        return library.book(key, FaxMachines.KEPT);
    }

    /** A Lua string as text: UTF-8 if it is that, else one character a byte. */
    private static String text(Object value, String what) {
        if (!(value instanceof String raw)) throw new NetException("invalid", what + " must be text");
        var bytes = raw.getBytes(StandardCharsets.ISO_8859_1);
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return raw;
        }
    }

    private static ByteBuffer utf8(String value) {
        return ByteBuffer.wrap(value.getBytes(StandardCharsets.UTF_8));
    }

    /** {@code counts}: whether the computer may see what the inbox holds. */
    public void state(Map<String, Object> out, boolean counts) {
        out.put("printer", fax.printer());
        if (!counts) return;
        var book = found();
        var received = book == null ? List.<FaxBook.Received>of() : book.received();
        int free = 0;
        for (int slot = FaxBlockEntity.OUTPUT; slot < FaxBlockEntity.SIZE; slot++) {
            if (fax.getItem(slot).isEmpty()) free++;
        }
        out.put("paper", fax.getItem(FaxBlockEntity.PAPER).getCount());
        out.put("ink", fax.getItem(FaxBlockEntity.INK).getCount());
        out.put("outputFree", free);
        out.put("stored", received.size());
        out.put("unacked", received.stream().filter(f -> !f.acked()).count());
        out.put("capacity", FaxMachines.KEPT);
    }

    /** {@code {to, title?, pages = {..} | text = .., ref?}}; returns the fax id. */
    /** Sends the document lying in the slot, as the screen's Send button does. Returns the fax's id. */
    public String sendDocument(String to) {
        var document = FaxDocuments.read(fax.getItem(FaxBlockEntity.DOCUMENT));
        if (document == null) throw new NetException("not_found", "there is no document in the machine's slot");
        service.faxes().blockPresent(node);
        return library.send(service.engine().faxes(), key, FaxMachines.KEPT,
                service.engine().phones().hostId(node), to.strip(), document, "");
    }

    /** {@code {title, pages}} of the document in the slot, {@code {problem=code}}, or null if the slot is empty. */
    public Map<String, Object> document() {
        try {
            var document = FaxDocuments.read(fax.getItem(FaxBlockEntity.DOCUMENT));
            if (document == null) return null;
            return Map.of("title", utf8(document.title()), "pages", document.pages().size());
        } catch (NetException e) {
            return Map.of("problem", e.code);
        }
    }

    public List<String> blocked() {
        var book = found();
        return book == null ? List.of() : book.blocked();
    }

    public String send(Map<?, ?> message) {
        var to = text(message.get("to"), "to").strip();
        var title = message.get("title") == null ? "" : text(message.get("title"), "title");
        var ref = message.get("ref") == null ? "" : text(message.get("ref"), "ref");
        if (message.get("ref") != null && !ref.matches("[\\x20-\\x7e]{1,64}")) {
            throw new NetException("invalid", "ref: 1 to 64 plain characters");
        }
        var book = book();
        // Asked again under the same name: nothing is read, checked or sent twice.
        if (!ref.isEmpty() && book.ref(ref) != null) return book.ref(ref).id();
        boolean written = message.get("text") != null;
        if (written == (message.get("pages") != null)) throw new NetException("invalid", "give pages or text");
        FaxDocument document;
        if (written) {
            document = FaxDocuments.written(title, text(message.get("text"), "text"));
        } else {
            if (!(message.get("pages") instanceof Map<?, ?> table)) {
                throw new NetException("invalid", "pages is a list of texts");
            }
            if (table.size() > FaxDocument.MAX_PAGES) throw new NetException("too_long", "at most 16 pages");
            var pages = new ArrayList<String>();
            for (int i = 1; i <= table.size(); i++) {
                var page = text(table.get((double) i), "each page");
                // Refused rather than trimmed away by the cleaning of documents.
                if (FaxDocument.clean(page).isBlank() && i == table.size()) {
                    throw new NetException("empty", "the last page is blank");
                }
                pages.add(page);
            }
            document = FaxDocuments.pages(title, pages);
        }
        service.faxes().blockPresent(node);
        return library.send(service.engine().faxes(), key, FaxMachines.KEPT,
                service.engine().phones().hostId(node), to, document, ref);
    }

    private static Map<String, Object> sent(FaxBook.Sent entry) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", entry.id());
        if (!entry.ref().isEmpty()) out.put("ref", utf8(entry.ref()));
        out.put("to", utf8(entry.to()));
        out.put("state", entry.state());
        out.put("pages", entry.pages());
        out.put("at", entry.at());
        out.put("hash", entry.hash());
        if (!entry.receiptToken().isEmpty()) out.put("receiptToken", utf8(entry.receiptToken()));
        return out;
    }

    public Map<String, Object> status(String idOrRef) {
        var book = found();
        var wanted = text(idOrRef, "id");
        if (book != null) {
            var ref = book.ref(wanted);
            var id = ref == null ? wanted : ref.id();
            for (var entry : book.sent()) {
                if (entry.id().equals(id)) return sent(entry);
            }
            // Older than the sent list: the reference still says how it ended.
            if (ref != null) {
                var out = new LinkedHashMap<String, Object>();
                out.put("id", ref.id());
                out.put("ref", utf8(ref.ref()));
                out.put("state", ref.state());
                return out;
            }
        }
        throw new NetException("not_found", "no such fax was sent");
    }

    public List<Map<String, Object>> sent() {
        var book = found();
        return book == null ? List.of() : book.sent().stream().map(FaxPrograms::sent).toList();
    }

    /** {@code {after?, unacked?, limit?}}: oldest first, at most 20. */
    public List<Map<String, Object>> inbox(Map<?, ?> options) {
        double after = options.get("after") instanceof Number n ? n.doubleValue() : 0;
        boolean unacked = Boolean.TRUE.equals(options.get("unacked"));
        int limit = options.get("limit") instanceof Number n ? (int) Math.clamp(n.longValue(), 1, LIST) : LIST;
        var out = new ArrayList<Map<String, Object>>();
        var book = found();
        if (book == null) return out;
        for (var f : book.received()) {
            if (f.seq() <= after || unacked && f.acked() || out.size() >= limit) continue;
            var entry = new LinkedHashMap<String, Object>();
            entry.put("seq", f.seq());
            entry.put("id", f.id());
            entry.put("from", utf8(f.from()));
            entry.put("verified", f.verified());
            entry.put("at", f.at());
            entry.put("title", utf8(f.document().title()));
            entry.put("pages", f.document().pages().size());
            entry.put("hash", f.document().hash());
            entry.put("printed", fax.printedPages(f));
            entry.put("acked", f.acked());
            out.add(entry);
        }
        return out;
    }

    private FaxBook.Received received(int seq) {
        var book = found();
        var entry = book == null ? null : book.find(seq);
        if (entry == null) throw new NetException("not_found", "no such fax");
        return entry;
    }

    public ByteBuffer read(int seq, int page) {
        var pages = received(seq).document().pages();
        if (page < 1 || page > pages.size()) throw new NetException("not_found", "no such page");
        return utf8(pages.get(page - 1));
    }

    public void ack(int seq) {
        received(seq);
        if (book().ack(seq)) library.changed(key);
    }

    public void print(int seq) {
        var entry = received(seq);
        fax.print(library, key, book(), entry);
    }

    public void delete(int seq) {
        received(seq);
        book().delete(seq);
        library.changed(key);
    }

    private static String number(String value) {
        var number = text(value, "number").strip();
        if (PhoneNames.parse(number) == null) throw new NetException("invalid", "not a number");
        return number;
    }

    public void block(String number) {
        if (!book().block(number(number))) throw new NetException("limit", "the block list is full");
        library.changed(key);
    }

    public void unblock(String number) {
        book().unblock(text(number, "number").strip());
        library.changed(key);
    }

    public List<Map<String, Object>> contacts() {
        var book = found();
        var out = new ArrayList<Map<String, Object>>();
        if (book == null) return out;
        for (var contact : book.contacts()) {
            out.add(Map.of("name", utf8(contact.name()), "number", utf8(contact.number())));
        }
        return out;
    }

    public void saveContact(String name, String number) {
        var clean = FaxDocument.cleanTitle(text(name, "name"));
        if (clean.isEmpty() || clean.length() > 32) throw new NetException("invalid", "a name of 1 to 32 characters");
        if (!book().saveContact(clean, number(number))) throw new NetException("limit", "the contacts are full");
        library.changed(key);
    }

    public void deleteContact(String name) {
        book().deleteContact(text(name, "name"));
        library.changed(key);
    }

    /** Changes {@code autoPrint} and {@code knownOnly} where given; returns both. */
    public Map<String, Object> settings(Map<?, ?> changes) {
        for (var entry : changes.entrySet()) {
            if (!("autoPrint".equals(entry.getKey()) || "knownOnly".equals(entry.getKey()))
                    || !(entry.getValue() instanceof Boolean)) {
                throw new NetException("invalid", "autoPrint and knownOnly are true or false");
            }
        }
        var book = book();
        if (changes.get("autoPrint") instanceof Boolean on) book.autoPrint(on);
        if (changes.get("knownOnly") instanceof Boolean on) book.knownOnly(on);
        if (!changes.isEmpty()) library.changed(key);
        return Map.of("autoPrint", book.autoPrint(), "knownOnly", book.knownOnly());
    }
}
