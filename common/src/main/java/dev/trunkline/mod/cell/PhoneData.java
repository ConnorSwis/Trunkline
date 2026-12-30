package dev.trunkline.mod.cell;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.persist.PersistException;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.phone.CallFilter;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneEndpoint;
import dev.trunkline.core.phone.PhoneNames;
import dev.trunkline.mod.cell.web.CookieJar;
import dev.trunkline.mod.cell.web.WebUrl;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Everything one cellphone remembers: its number, settings, contacts, recent calls, messages, bookmarks and
 * cookies. Every list is bounded; the oldest history goes first, while contacts and bookmarks refuse to grow
 * past their limit. Inputs are validated here, whoever calls. Not thread safe (server thread).
 */
public final class PhoneData {
    public static final int MAX_CONTACTS = 100;
    public static final int MAX_RECENTS = 50;
    public static final int MAX_MESSAGES = 200;
    /** When the list is full, what one sender (or all unproven ones together) may hold before theirs go first. */
    private static final int SENDER_SHARE = 50;
    public static final int MAX_BOOKMARKS = 50;
    public static final int MAX_NAME = 32;
    public static final int MAX_NOTE = 100;
    public static final int MAX_TITLE = 48;
    public static final int MAX_URL = 256;
    public static final int RINGTONES = 6;
    public static final int WALLPAPERS = 8;
    public static final int MAX_TRUSTED = 32;
    public static final int MAX_BLOCKED = 50;
    private static final int MAX_MISSED = 99;

    /** Forwarding the phone asks its exchange for. */
    public static final int FORWARD_OFF = 0, FORWARD_ALWAYS = 1, FORWARD_FALLBACK = 2;

    /** A contact with id 0 is a new one. */
    public record Contact(int id, String name, String number, String note) {
    }

    /** {@code at} is epoch seconds; {@code seconds} is how long the two talked. */
    public record Recent(int id, String peer, boolean outgoing, boolean answered, long at, int seconds,
            boolean verified) {
        public Recent(int id, String peer, boolean outgoing, boolean answered, long at, int seconds) {
            this(id, peer, outgoing, answered, at, seconds, false);
        }
    }

    public enum Delivery {
        SENDING, DELIVERED, STORED, FAILED, RECEIVED
    }

    /**
     * {@code key} identifies it on this phone, {@code id} on the network. {@code verified} means the exchange
     * vouched for the sender; if not, {@code address} is where it really came from. {@code signed} means the
     * sender's exchange proved who it is with its domain's certificate (the check mark).
     */
    public record Message(int key, String id, String peer, boolean outgoing, String text, long at, Delivery state,
            String error, boolean read, boolean verified, String address, boolean signed) {
        public Message(int key, String id, String peer, boolean outgoing, String text, long at, Delivery state,
                String error, boolean read, boolean verified, String address) {
            this(key, id, peer, outgoing, text, at, state, error, read, verified, address, false);
        }

        Message with(Delivery next, String why) {
            return new Message(key, id, peer, outgoing, text, at, next, why, read, verified, address, signed);
        }

        Message of(String other) {
            return new Message(key, id, other, outgoing, text, at, state, error, read, verified, address, signed);
        }

        Message asRead() {
            return new Message(key, id, peer, outgoing, text, at, state, error, true, verified, address, signed);
        }
    }

    public record Bookmark(int id, String title, String url) {
    }

    /**
     * The PIN for confirming: only a salted hash is kept. {@code failures} counts the tries since the last right one,
     * {@code waitUntil} (epoch milliseconds) is when the next one may be made.
     */
    public record Pin(byte[] salt, byte[] hash, int failures, long waitUntil) {
    }

    /** Wrong tries before there are waits, the first wait and the longest one, in seconds. */
    public static final int PIN_TRIES = 5;
    private static final int PIN_WAIT = 30;
    private static final int PIN_LONGEST = 3600;

    public record Settings(int ringtone, boolean silent, int wallpaper) {
        public Settings {
            if (ringtone < 0 || ringtone >= RINGTONES) throw invalid("no such ringtone");
            if (wallpaper < 0 || wallpaper >= WALLPAPERS) throw invalid("no such wallpaper");
        }
    }

    public final UUID id;
    /** The hardware address of its radio; the engine keeps the chosen Wi-Fi network under it. */
    long deviceId;
    PhoneConfig config;
    Settings settings = new Settings(0, false, 0);
    private final List<Contact> contacts = new ArrayList<>();
    private final List<Recent> recents = new ArrayList<>();
    private final List<Message> messages = new ArrayList<>();
    private final List<Bookmark> bookmarks = new ArrayList<>();
    final CookieJar cookies = new CookieJar();
    private final List<String> trusted = new ArrayList<>();
    private Pin pin;
    private final List<String> blocked = new ArrayList<>();
    private boolean doNotDisturb;
    private String forwardTo = "";
    private int forwardMode;
    private int missed;
    private int nextId = 1;
    private KnownNetworks wifi = new KnownNetworks();


    /** The domain which bare numbers here are on: that of the number in effect, the SIM's or the phone's own. */
    private String domain;
    /** Whether {@link #domain} was said; until then it is that of {@link #config}. */
    private boolean domainSaid;
    private String home = "";
    private final List<String> dismissed = new ArrayList<>();

    public static final int MAX_DISMISSED = 16;

    public PhoneData(UUID id) {
        this.id = id;
    }

    static NetException invalid(String message) {
        return new NetException("invalid", message);
    }

    /** One line of 1..max characters (or empty, if allowed), without control characters. */
    static String line(String what, String value, int max, boolean optional) {
        var text = value == null ? "" : value.strip();
        if (text.isEmpty() && !optional) throw invalid(what + " is required");
        if (text.length() > max || text.chars().anyMatch(Character::isISOControl)) {
            throw invalid(what + " is at most " + max + " characters on one line");
        }
        return text;
    }

    /** The networks it remembers. */
    public KnownNetworks wifi() {
        return wifi;
    }

    public PhoneConfig config() {
        return config;
    }

    /** The domain which bare numbers here are on, or null. */
    public String domain() {
        return domainSaid ? domain : config == null ? null : config.domain();
    }

    /** Sets or (null) removes the number; what is stored keeps meaning the same telephones. */
    void configure(PhoneConfig next) {
        builtin(next);
        rebase(next == null ? null : next.domain());
    }

    /**
     * The phone's own number, without saying which number is in effect: with a SIM inserted that is the SIM's,
     * and {@link #rebase} follows it.
     */
    void builtin(PhoneConfig next) {
        domain = domain();
        domainSaid = true;
        config = next;
    }

    /** The number in effect is now on {@code next}; what is stored keeps meaning the same telephones. */
    void rebase(String next) {
        var old = domain();
        domain = next;
        domainSaid = true;
        if (old != null && !old.equals(next)) {
            contacts.replaceAll(c -> new Contact(c.id(), c.name(), qualify(c.number(), old), c.note()));
        }
        blocked.replaceAll(n -> normalise(qualify(n, old)));
        recents.replaceAll(r -> new Recent(r.id(), normalise(qualify(r.peer(), old)), r.outgoing(), r.answered(),
                r.at(), r.seconds(), r.verified()));
        messages.replaceAll(m -> m.of(normalise(qualify(m.peer(), old))));
    }

    /** A bare number meant one on {@code domain}. */
    private static String qualify(String identity, String domain) {
        var parsed = PhoneNames.parse(identity);
        if (domain == null || parsed == null || parsed.address() != null || parsed.domain() != null) return identity;
        return parsed.number() + "@" + domain;
    }

    public Settings settings() {
        return settings;
    }

    public void settings(Settings next) {
        settings = next;
    }

    private static final java.util.regex.Pattern ENGINE =
            java.util.regex.Pattern.compile("(?=.{3,100}$)[a-z0-9-]+(\\.[a-z0-9-]+)+");

    /** The search engine the holder chose for the browser's start page, or "" for the server's. */
    private String searchEngine = "";

    public String searchEngine() {
        return searchEngine;
    }

    public void searchEngine(String typed) {
        var next = typed == null ? "" : typed.strip().toLowerCase(java.util.Locale.ROOT);
        if (!next.isEmpty() && !ENGINE.matcher(next).matches()) {
            throw new NetException("invalid", "type the name of a search engine");
        }
        searchEngine = next;
    }

    /** A number as it is stored and compared: without this phone's own domain. */
    public String normalise(String identity) {
        var parsed = PhoneNames.parse(identity);
        if (parsed == null) return identity;
        if (parsed.address() == null && parsed.domain() != null && parsed.domain().equals(domain())) {
            return parsed.number();
        }
        return parsed.toString();
    }

    // ---- contacts ----

    public List<Contact> contacts() {
        var out = new ArrayList<>(contacts);
        out.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
        return out;
    }

    public Contact contact(int contactId) {
        return contacts.stream().filter(c -> c.id() == contactId).findFirst()
                .orElseThrow(() -> new NetException("not_found", "no such contact"));
    }

    /** Creates (id 0) or changes a contact and returns it as stored. */
    public Contact saveContact(Contact contact) {
        var name = line("name", contact.name(), MAX_NAME, false);
        var number = line("number", contact.number(), 128, false);
        if (PhoneNames.parse(number) == null) throw invalid("use a number, number@domain or ip:10.0.1.7");
        var note = line("note", contact.note(), MAX_NOTE, true);
        if (contact.id() == 0) {
            if (contacts.size() >= MAX_CONTACTS) throw new NetException("limit", "the contact list is full");
            var added = new Contact(nextId++, name, number, note);
            contacts.add(added);
            return added;
        }
        int index = contacts.indexOf(contact(contact.id()));
        var changed = new Contact(contact.id(), name, number, note);
        contacts.set(index, changed);
        return changed;
    }

    public void deleteContact(int contactId) {
        contacts.remove(contact(contactId));
    }

    /** The name of the contact with this number, or null. */
    public String nameOf(String identity) {
        var wanted = normalise(identity);
        return contacts.stream().filter(c -> normalise(c.number()).equals(wanted)).map(Contact::name).findFirst()
                .orElse(null);
    }

    // ---- recents ----

    /** Newest first. */
    public List<Recent> recents() {
        return recents.reversed().stream().toList();
    }

    void addRecent(String peer, boolean outgoing, boolean answered, long at, int seconds) {
        addRecent(peer, outgoing, answered, at, seconds, false);
    }

    void addRecent(String peer, boolean outgoing, boolean answered, long at, int seconds, boolean verified) {
        recents.add(new Recent(nextId++, normalise(peer), outgoing, answered, at, seconds, verified));
        while (recents.size() > MAX_RECENTS) recents.removeFirst();
    }

    public void deleteRecent(int recentId) {
        if (!recents.removeIf(r -> r.id() == recentId)) throw new NetException("not_found", "no such call");
    }

    public void clearRecents() {
        recents.clear();
    }

    // ---- messages ----

    /** Oldest first. */
    public List<Message> messages() {
        return List.copyOf(messages);
    }

    public List<Message> conversation(String peer) {
        var wanted = normalise(peer);
        return messages.stream().filter(m -> m.peer().equals(wanted)).toList();
    }

    public int unread() {
        return (int) messages.stream().filter(m -> !m.read()).count();
    }

    private void append(Message message) {
        messages.add(message);
        while (messages.size() > MAX_MESSAGES) messages.remove(leastWanted());
    }

    /**
     * What makes room: the oldest of a flood, so that nobody can push out the other conversations. Senders which
     * the exchange does not vouch for can claim any name, so they are told apart by address and share one limit.
     */
    private Message leastWanted() {
        var unproven = messages.stream().filter(m -> !m.outgoing() && !m.verified()).toList();
        if (unproven.size() > SENDER_SHARE) return oldestOfLargest(unproven, Message::address);
        var proven = messages.stream().filter(m -> !m.outgoing() && m.verified()).toList();
        var first = proven.isEmpty() ? null : oldestOfLargest(proven, Message::peer);
        if (first != null && proven.stream().filter(m -> m.peer().equals(first.peer())).count() > SENDER_SHARE) {
            return first;
        }
        return messages.getFirst();
    }

    private static Message oldestOfLargest(List<Message> list, Function<Message, String> sender) {
        var groups = list.stream().collect(Collectors.groupingBy(sender, LinkedHashMap::new, Collectors.toList()));
        return groups.values().stream().max(Comparator.comparingInt(List::size)).orElseThrow().getFirst();
    }

    Message addOutgoing(String networkId, String peer, String text, long at) {
        var message = new Message(nextId++, networkId, normalise(peer), true, text, at, Delivery.SENDING, "", true,
                true, "");
        append(message);
        return message;
    }

    /** False if this message is here already. */
    boolean addIncoming(String networkId, String from, String text, long at, boolean verified, String address) {
        return addIncoming(networkId, from, text, at, verified, address, false);
    }

    boolean addIncoming(String networkId, String from, String text, long at, boolean verified, String address,
            boolean signed) {
        var peer = normalise(from);
        if (messages.stream().anyMatch(m -> !m.outgoing() && m.id().equals(networkId) && m.peer().equals(peer))) {
            return false;
        }
        append(new Message(nextId++, networkId, peer, false, text, at, Delivery.RECEIVED, "", false, verified,
                address, signed));
        return true;
    }

    public Message message(int key) {
        return messages.stream().filter(m -> m.key() == key).findFirst()
                .orElseThrow(() -> new NetException("not_found", "no such message"));
    }

    /** Records what became of an outgoing message; it may have been deleted meanwhile. */
    void deliveryOf(int key, Delivery state, String error) {
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i).key() == key) messages.set(i, messages.get(i).with(state, error));
        }
    }

    /** Whatever was still on its way when the phone left the network did not arrive, as far as we know. */
    void failPending(String why) {
        messages.replaceAll(m -> m.state() == Delivery.SENDING ? m.with(Delivery.FAILED, why) : m);
    }

    public void deleteMessage(int key) {
        messages.remove(message(key));
    }

    public void deleteConversation(String peer) {
        var wanted = normalise(peer);
        messages.removeIf(m -> m.peer().equals(wanted));
    }

    /** True if something was unread. */
    public boolean markRead(String peer) {
        var wanted = normalise(peer);
        boolean any = messages.stream().anyMatch(m -> !m.read() && m.peer().equals(wanted));
        messages.replaceAll(m -> m.peer().equals(wanted) ? m.asRead() : m);
        return any;
    }

    public static void checkText(String text) {
        if (text == null || text.isEmpty()
                || text.getBytes(StandardCharsets.UTF_8).length > PhoneEndpoint.MAX_MESSAGE_BYTES
                || !text.codePoints().allMatch(c -> c == '\n'
                        || !Character.isISOControl(c) && (c < 0xD800 || c > 0xDFFF))) {
            throw invalid("a message is 1..500 bytes of text");
        }
    }

    // ---- bookmarks ----

    public List<Bookmark> bookmarks() {
        return List.copyOf(bookmarks);
    }

    /** Creates (id 0) or changes a bookmark. */
    public Bookmark saveBookmark(Bookmark bookmark) {
        var url = line("address", bookmark.url(), MAX_URL, false);
        var title = line("title", bookmark.title(), MAX_TITLE, true);
        if (title.isEmpty()) title = url.length() > MAX_TITLE ? url.substring(0, MAX_TITLE) : url;
        if (bookmark.id() == 0) {
            if (bookmarks.size() >= MAX_BOOKMARKS) throw new NetException("limit", "too many bookmarks");
            var added = new Bookmark(nextId++, title, url);
            bookmarks.add(added);
            return added;
        }
        var changed = new Bookmark(bookmark.id(), title, url);
        bookmarks.set(indexOfBookmark(bookmark.id()), changed);
        return changed;
    }

    private int indexOfBookmark(int bookmarkId) {
        for (int i = 0; i < bookmarks.size(); i++) {
            if (bookmarks.get(i).id() == bookmarkId) return i;
        }
        throw new NetException("not_found", "no such bookmark");
    }

    /** Moves a bookmark up (-1) or down (1). */
    public void moveBookmark(int bookmarkId, int by) {
        int from = indexOfBookmark(bookmarkId);
        int to = Math.clamp(from + Integer.signum(by), 0, bookmarks.size() - 1);
        bookmarks.add(to, bookmarks.remove(from));
    }

    public void deleteBookmark(int bookmarkId) {
        bookmarks.remove(indexOfBookmark(bookmarkId));
    }

    // ---- calls: block list, do not disturb, forwarding, missed calls ----

    public List<String> blocked() {
        return List.copyOf(blocked);
    }

    public boolean doNotDisturb() {
        return doNotDisturb;
    }

    public String forwardTo() {
        return forwardTo;
    }

    public int forwardMode() {
        return forwardMode;
    }

    /** Calls missed since the recents were last looked at. */
    public int missed() {
        return missed;
    }

    public void missedCall() {
        missed = Math.min(MAX_MISSED, missed + 1);
    }

    public void seenMissed() {
        missed = 0;
    }

    public void block(String number, boolean on) {
        toggle(blocked, number, on, MAX_BLOCKED, "the block list is full");
    }

    private void toggle(List<String> list, String number, boolean on, int max, String full) {
        var text = line("number", number, 128, false);
        if (PhoneNames.parse(text) == null) throw invalid("use a number, number@domain or ip:10.0.1.7");
        var wanted = normalise(text);
        if (!on) {
            list.remove(wanted);
        } else if (!list.contains(wanted)) {
            if (list.size() >= max) throw new NetException("limit", full);
            list.add(wanted);
        }
    }

    public void doNotDisturb(boolean on) {
        doNotDisturb = on;
    }

    /** {@code mode} is a FORWARD constant; a number is needed unless it is off. */
    public void forward(String to, int mode) {
        if (mode < FORWARD_OFF || mode > FORWARD_FALLBACK) throw invalid("no such forwarding");
        var text = line("number", to, 128, mode == FORWARD_OFF);
        var parsed = PhoneNames.parse(text);
        if (mode != FORWARD_OFF && (parsed == null || parsed.address() != null)) {
            throw invalid("forward to a number or number@domain");
        }
        forwardTo = text;
        forwardMode = mode;
    }

    /**
     * The do not disturb and block list as they are now, in a form which may be asked from any thread.
     * {@code silenced} is told of a call which do not disturb turned away, so that it shows as missed.
     */
    public CallFilter screen(BiConsumer<String, Boolean> silenced) {
        var own = domain();
        var no = Set.copyOf(blocked);
        boolean quiet = doNotDisturb;
        return (kind, from, verified) -> {
            var parsed = PhoneNames.parse(from);
            var who = parsed == null ? from : parsed.address() == null && own != null
                    && own.equals(parsed.domain()) ? parsed.number() : parsed.toString();
            if (no.contains(who)) return false;
            // Do not disturb is about ringing: texts wait quietly anyway.
            if (!quiet || kind != CallFilter.Kind.CALL) return true;
            silenced.accept(from, verified);
            return false;
        };
    }

    // ---- trusted authorities ----

    /** The authorities whose word this phone takes. */
    public List<String> trusted() {
        return List.copyOf(trusted);
    }

    public void trust(String authority) {
        if (trusted.contains(authority)) return;
        if (trusted.size() >= MAX_TRUSTED) throw new NetException("limit", "too many trusted authorities");
        trusted.add(authority);
    }

    public void distrust(String authority) {
        trusted.remove(authority);
    }

    // ---- the PIN ----

    public boolean hasPin() {
        return pin != null;
    }

    /** Seconds until the PIN may be tried again, or 0. */
    public int pinWait(long time) {
        long left = pin == null ? 0 : pin.waitUntil() - time;
        return left <= 0 ? 0 : (int) Math.min(PIN_LONGEST, (left + 999) / 1000);
    }

    /**
     * Starts one try: it counts as wrong until {@link #pinPassed}, so that a try which is never finished is not
     * a free one. Returns what to check against.
     */
    public Pin tryPin(long time) {
        if (pin == null) throw new NetException("pin_changed", "no PIN is set");
        if (pinWait(time) > 0) throw new NetException("pin_wait", "too many wrong tries");
        int failures = Math.min(pin.failures() + 1, 1000);
        long wait = failures < PIN_TRIES ? 0
                : Math.min(PIN_LONGEST, (long) PIN_WAIT << Math.min(failures - PIN_TRIES, 10));
        pin = new Pin(pin.salt(), pin.hash(), failures, wait == 0 ? 0 : time + wait * 1000);
        return pin;
    }

    /** Whether the PIN is still the one which was being checked. */
    public boolean pinIs(Pin checked) {
        return pin != null && checked != null && Arrays.equals(pin.salt(), checked.salt());
    }

    public void pinPassed() {
        if (pin != null) pin = new Pin(pin.salt(), pin.hash(), 0, 0);
    }

    public void setPin(byte[] salt, byte[] hash) {
        pin = new Pin(salt.clone(), hash.clone(), 0, 0);
    }

    public void removePin() {
        pin = null;
    }

    // ---- homepage and suggestions ----

    /** The homepage the holder chose, or "". */
    public String home() {
        return home;
    }

    /** "" removes it. */
    public void home(String typed) {
        var text = line("homepage", typed, MAX_URL, true);
        if (text.isEmpty()) {
            home = "";
            return;
        }
        var url = WebUrl.parse(text);
        if (url == null || url.toString().length() > MAX_URL) throw invalid("that is not an address");
        home = url.toString();
    }

    /** Whether the holder turned this suggestion down. */
    public boolean dismissed(String kind, String value) {
        return dismissed.contains(kind + " " + value);
    }

    /** Remembers at most {@link #MAX_DISMISSED}; the oldest goes first. */
    public void dismiss(String kind, String value) {
        var key = line("suggestion", kind + " " + value, MAX_URL, false);
        dismissed.remove(key);
        dismissed.add(key);
        while (dismissed.size() > MAX_DISMISSED) dismissed.removeFirst();
    }

    /**
     * Back to a new phone: number, contacts, history, bookmarks, cookies, keys, PIN, mail, networks and choices go.
     * Its identity and radio address stay, and ids are never used twice.
     */
    void reset() {
        config = null;
        domain = null;
        domainSaid = false;
        settings = new Settings(0, false, 0);
        contacts.clear();
        recents.clear();
        messages.clear();
        bookmarks.clear();
        cookies.clear();
        trusted.clear();
        pin = null;
        blocked.clear();
        doNotDisturb = false;
        forwardTo = "";
        forwardMode = FORWARD_OFF;
        missed = 0;
        wifi = new KnownNetworks();
        searchEngine = "";
        home = "";
        dismissed.clear();
    }

    /** A phone which holds nothing: it may be dropped to make room. */
    boolean empty() {
        return config == null && contacts.isEmpty() && recents.isEmpty() && messages.isEmpty() && bookmarks.isEmpty()
                && blocked.isEmpty() && !doNotDisturb && forwardMode == 0 && pin == null && trusted.isEmpty() && wifi.isEmpty()
                && searchEngine.isEmpty()
                && home.isEmpty() && dismissed.isEmpty();
    }

    // ---- persistence ----

    Tree save() {
        var tree = new Tree().put("id", id.toString()).put("device", deviceId).put("next", nextId)
                .put("ringtone", settings.ringtone()).put("silent", settings.silent() ? 1 : 0)
                .put("wallpaper", settings.wallpaper());
        if (config != null) {
            var number = new Tree().put("number", config.number());
            if (config.domain() != null) number.put("domain", config.domain());
            if (config.exchange() != null) number.put("exchange", config.exchange());
            if (config.account() != null) number.put("account", config.account());
            if (config.password() != null) number.put("password", config.password());
            tree.put("config", number);
        }
        tree.put("contacts", contacts.stream().map(c -> new Tree().put("id", c.id()).put("name", c.name())
                .put("number", c.number()).put("note", c.note())).toList());
        tree.put("recents", recents.stream().map(r -> new Tree().put("id", r.id()).put("peer", r.peer())
                .put("out", r.outgoing() ? 1 : 0).put("answered", r.answered() ? 1 : 0).put("at", r.at())
                .put("seconds", r.seconds()).put("signed", r.verified() ? 1 : 0)).toList());
        tree.put("messages", messages.stream().map(m -> new Tree().put("key", m.key()).put("id", m.id())
                .put("peer", m.peer()).put("out", m.outgoing() ? 1 : 0).put("text", m.text()).put("at", m.at())
                .put("state", m.state().name()).put("error", m.error()).put("read", m.read() ? 1 : 0)
                .put("verified", m.verified() ? 1 : 0).put("address", m.address())
                .put("signed", m.signed() ? 1 : 0)).toList());
        tree.put("bookmarks", bookmarks.stream()
                .map(b -> new Tree().put("id", b.id()).put("title", b.title()).put("url", b.url())).toList());
        tree.put("cookies", cookies.all().stream().map(c -> new Tree().put("host", c.host()).put("name", c.name())
                .put("value", c.value()).put("path", c.path()).put("expires", c.expires())
                .put("secure", c.secure() ? 1 : 0)).toList());
        tree.put("trusted", List.copyOf(trusted));
        tree.put("blocked", List.copyOf(blocked));
        tree.put("calls", new Tree().put("dnd", doNotDisturb ? 1 : 0)
                .put("forward", forwardTo).put("mode", forwardMode).put("missed", missed));
        if (pin != null) {
            tree.put("pin", new Tree().put("salt", pin.salt()).put("hash", pin.hash()).put("failures", pin.failures())
                    .put("until", pin.waitUntil()));
        }
        tree.put("wifi", wifi.save());
        if (!searchEngine.isEmpty()) tree.put("search", searchEngine);
        // Absent, the own number's domain applies: data of a phone without a SIM is as it always was.
        if (!Objects.equals(domain(), config == null ? null : config.domain())) {
            tree.put("domain", domain() == null ? "" : domain());
        }
        if (!home.isEmpty()) tree.put("home", home);
        if (!dismissed.isEmpty()) tree.put("dismissed", List.copyOf(dismissed));
        return tree;
    }

    /** Throws for damaged data; lists longer than their limit keep their newest entries. */
    static PhoneData load(Tree tree) {
        try {
            var data = new PhoneData(UUID.fromString(tree.getString("id")));
            data.deviceId = tree.getLong("device");
            data.nextId = tree.getInt("next");
            data.settings = new Settings(tree.getInt("ringtone"), tree.getLong("silent") != 0,
                    tree.getInt("wallpaper"));
            if (tree.has("search")) data.searchEngine(tree.getString("search"));
            if (tree.has("config")) {
                var c = tree.getTree("config");
                data.config = new PhoneConfig(c.getString("number"), c.has("domain") ? c.getString("domain") : null,
                        c.has("exchange") ? c.getString("exchange") : null,
                        c.has("account") ? c.getString("account") : null,
                        c.has("password") ? c.getBytes("password") : null);
            }
            for (var t : newest(tree.getTrees("contacts"), MAX_CONTACTS)) {
                data.contacts.add(new Contact(t.getInt("id"), t.getString("name"), t.getString("number"),
                        t.getString("note")));
            }
            for (var t : newest(tree.getTrees("recents"), MAX_RECENTS)) {
                data.recents.add(new Recent(t.getInt("id"), t.getString("peer"), t.getLong("out") != 0,
                        t.getLong("answered") != 0, t.getLong("at"), t.getInt("seconds"),
                        t.has("signed") && t.getLong("signed") != 0));
            }
            for (var t : newest(tree.getTrees("messages"), MAX_MESSAGES)) {
                data.messages.add(new Message(t.getInt("key"), t.getString("id"), t.getString("peer"),
                        t.getLong("out") != 0, t.getString("text"), t.getLong("at"),
                        Delivery.valueOf(t.getString("state")), t.getString("error"), t.getLong("read") != 0,
                        t.getLong("verified") != 0, t.getString("address"),
                        t.has("signed") && t.getLong("signed") != 0));
            }
            for (var t : newest(tree.getTrees("bookmarks"), MAX_BOOKMARKS)) {
                data.bookmarks.add(new Bookmark(t.getInt("id"), t.getString("title"), t.getString("url")));
            }
            for (var t : newest(tree.getTrees("cookies"), CookieJar.MAX_COOKIES)) {
                data.cookies.add(new CookieJar.Cookie(t.getString("host"), t.getString("name"), t.getString("value"),
                        t.getString("path"), t.getLong("expires"), t.getLong("secure") != 0));
            }
            data.trusted.addAll(newest(tree.getStrings("trusted"), MAX_TRUSTED));
            if (tree.has("calls")) {
                data.blocked.addAll(newest(tree.getStrings("blocked"), MAX_BLOCKED));
                var calls = tree.getTree("calls");
                data.doNotDisturb = calls.getLong("dnd") != 0;
                data.forwardTo = calls.getString("forward");
                data.forwardMode = Math.clamp(calls.getInt("mode"), FORWARD_OFF, FORWARD_FALLBACK);
                data.missed = Math.clamp(calls.getInt("missed"), 0, MAX_MISSED);
            }
            if (tree.has("pin")) {
                var p = tree.getTree("pin");
                data.pin = new Pin(p.getBytes("salt"), p.getBytes("hash"), p.getInt("failures"), p.getLong("until"));
            }
            if (tree.has("wifi")) data.wifi = KnownNetworks.load(tree.getTree("wifi"));
            if (tree.has("home")) data.home = tree.getString("home");
            if (tree.has("dismissed")) {
                data.dismissed.addAll(newest(tree.getStrings("dismissed"), MAX_DISMISSED));
            }
            var saved = tree.has("domain") ? tree.getString("domain")
                    : data.config == null ? null : data.config.domain();
            data.domain = saved == null || saved.isEmpty() ? null : saved;
            data.domainSaid = true;
            // Stored peers on the own domain are kept in their short form.
            data.rebase(data.domain);
            data.failPending("offline");
            return data;
        } catch (PersistException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new PersistException("damaged phone data: " + e.getMessage());
        }
    }

    private static <T> List<T> newest(List<T> list, int max) {
        return list.subList(Math.max(0, list.size() - max), list.size());
    }
}
