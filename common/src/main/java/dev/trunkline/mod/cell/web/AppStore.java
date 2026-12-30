package dev.trunkline.mod.cell.web;

import dev.trunkline.core.persist.PersistException;
import dev.trunkline.core.persist.Tree;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The stored form of the web apps of all phones ({@code webapps.dat}): the records and their tree. A tree of a newer
 * version or a damaged one is refused with {@link PersistException}; the caller then leaves the file alone.
 *
 * <p>Owner: webapps.
 */
final class AppStore {
    static final long VERSION = 1;
    /** Upper bounds applied when reading, so that a hand-edited file cannot grow without end. */
    private static final int LOAD_APPS = 64;
    private static final int LOAD_NOTICES = 256;
    static final int MAX_HOSTS = 64;
    static final int MAX_STORE = 16 * 1024;
    static final int MAX_DOCUMENT = 64 * 1024;
    static final int MAX_DOCUMENTS = 256 * 1024;
    static final int MAX_SIM_APPS = 4;

    /** One value an app keeps on the phone. */
    record Entry(int id, String key, String value, long at) {
    }

    /** One installed app. {@code keyHash} is the owner key seen at install; "" link means not subscribed. */
    static final class App {
        String id;
        String host;
        String keyHash;
        String name;
        String version = "";
        String icon = "";
        String start = "/";
        /** The manifest asked for notices. */
        boolean mayNotify;
        boolean notify;
        boolean muted;
        /** The domain changed hands: kept to say so, does nothing until installed again. */
        boolean newOwner;
        String link = "";
        /**
         * Seed of the key this phone made for this app alone: it signs what the holder confirms and speaks for the
         * notice subscription. Never sent and never shared between apps.
         */
        byte[] seed = new byte[0];
        long counter;
        /** Highest sequence number stored, and the highest one known to be on disk. */
        long seen;
        long acked;

        /** The permissions the manifest asked for, and those the holder allows ({@link PhoneTools}). */
        int asks;
        int allowed;
        final List<Entry> store = new ArrayList<>();
        int nextEntry = 1;
        /** The app's start page as last fetched, which opens without a signal; empty if none. */
        byte[] document = new byte[0];

        void unsubscribe() {
            link = "";
            seen = 0;
            acked = 0;
        }
    }

    /** A stored notice. Times are epoch milliseconds. */
    record Notice(int key, String app, long seq, String title, String body, String path, long at, long expires,
            boolean read) {
        Notice asRead() {
            return new Notice(key, app, seq, title, body, path, at, expires, true);
        }
    }

    /** Everything of one phone. */
    static final class Phone {
        int nextApp = 1;
        int nextKey = 1;
        final Map<String, App> apps = new LinkedHashMap<>();
        final List<Notice> notices = new ArrayList<>();
        /** Owner key last proven for hosts whose cookies it guards; "" drops the cookies at the next visit. */
        final LinkedHashMap<String, String> hosts = new LinkedHashMap<>();
        /** The installed apps opened for calls and for texts, or "". */
        String callsApp = "";
        String textsApp = "";
        /** Apps a SIM offered, waiting for the holder's answer. */
        final List<String> offered = new ArrayList<>();

        boolean empty() {
            return apps.isEmpty() && notices.isEmpty() && hosts.isEmpty() && offered.isEmpty();
        }
    }

    private AppStore() {
    }

    static Tree save(Map<UUID, Phone> phones) {
        var list = new ArrayList<Tree>();
        for (var entry : phones.entrySet()) {
            var phone = entry.getValue();
            if (phone.empty()) continue;
            var apps = new ArrayList<Tree>();
            for (var app : phone.apps.values()) {
                var store = new ArrayList<Tree>();
                for (var e : app.store) {
                    store.add(new Tree().put("id", e.id()).put("key", e.key()).put("value", e.value())
                            .put("at", e.at()));
                }
                apps.add(new Tree().put("asks", app.asks).put("allowed", app.allowed).put("store", store)
                        .put("nextEntry", app.nextEntry).put("document", app.document.clone()).put("id", app.id).put("host", app.host).put("key", app.keyHash)
                        .put("name", app.name).put("version", app.version).put("icon", app.icon)
                        .put("start", app.start).put("may", flag(app.mayNotify)).put("notify", flag(app.notify))
                        .put("muted", flag(app.muted)).put("newOwner", flag(app.newOwner)).put("link", app.link)
                        .put("seed", app.seed.clone()).put("counter", app.counter).put("seen", app.seen));
            }
            var notices = new ArrayList<Tree>();
            for (var n : phone.notices) {
                notices.add(new Tree().put("key", n.key()).put("app", n.app()).put("seq", n.seq())
                        .put("title", n.title()).put("body", n.body()).put("path", n.path()).put("at", n.at())
                        .put("expires", n.expires()).put("read", flag(n.read())));
            }
            var hosts = new ArrayList<Tree>();
            phone.hosts.forEach((host, key) -> hosts.add(new Tree().put("host", host).put("key", key)));
            list.add(new Tree().put("id", entry.getKey().toString()).put("nextApp", phone.nextApp)
                    .put("nextKey", phone.nextKey).put("apps", apps).put("notices", notices).put("hosts", hosts)
                    .put("callsApp", phone.callsApp).put("textsApp", phone.textsApp)
                    .put("offered", List.copyOf(phone.offered)));
        }
        return new Tree().put("v", VERSION).put("phones", list);
    }

    private static long flag(boolean on) {
        return on ? 1 : 0;
    }

    static Map<UUID, Phone> load(Tree tree) {
        long version = tree.getLong("v");
        if (version > VERSION) throw new PersistException("webapps were written by a newer version");
        var out = new LinkedHashMap<UUID, Phone>();
        for (var t : tree.getTrees("phones")) {
            var phone = new Phone();
            phone.nextApp = t.getInt("nextApp");
            phone.nextKey = t.getInt("nextKey");
            for (var a : t.getTrees("apps")) {
                if (phone.apps.size() >= LOAD_APPS) break;
                var app = new App();
                app.id = a.getString("id");
                app.host = a.getString("host");
                app.keyHash = a.getString("key");
                app.name = a.getString("name");
                app.version = a.getString("version");
                app.icon = a.getString("icon");
                app.start = a.getString("start");
                app.mayNotify = a.getLong("may") != 0;
                app.notify = a.getLong("notify") != 0;
                app.muted = a.getLong("muted") != 0;
                app.newOwner = a.getLong("newOwner") != 0;
                app.link = a.getString("link");
                app.seed = a.getBytes("seed").clone();
                app.counter = a.getLong("counter");
                app.seen = a.getLong("seen");
                if (a.has("asks")) {
                    app.asks = a.getInt("asks") & PhoneTools.ALL;
                    app.allowed = a.getInt("allowed") & app.asks;
                    app.nextEntry = a.getInt("nextEntry");
                    app.document = a.getBytes("document").clone();
                    for (var e : a.getTrees("store")) {
                        app.store.add(new Entry(e.getInt("id"), e.getString("key"), e.getString("value"),
                                e.getLong("at")));
                    }
                }
                // What was read from the disk is on the disk.
                app.acked = app.seen;
                if (!app.link.isEmpty() && app.seed.length != 32) app.unsubscribe();
                phone.apps.put(app.id, app);
            }
            for (var n : t.getTrees("notices")) {
                if (phone.notices.size() >= LOAD_NOTICES) break;
                phone.notices.add(new Notice(n.getInt("key"), n.getString("app"), n.getLong("seq"),
                        n.getString("title"), n.getString("body"), n.getString("path"), n.getLong("at"),
                        n.getLong("expires"), n.getLong("read") != 0));
            }
            for (var h : t.getTrees("hosts")) {
                if (phone.hosts.size() >= MAX_HOSTS) break;
                phone.hosts.put(h.getString("host"), h.getString("key"));
            }
            if (t.has("offered")) {
                phone.callsApp = t.getString("callsApp");
                phone.textsApp = t.getString("textsApp");
                t.getStrings("offered").stream().limit(MAX_SIM_APPS).forEach(phone.offered::add);
            }
            try {
                out.put(UUID.fromString(t.getString("id")), phone);
            } catch (IllegalArgumentException e) {
                throw new PersistException("not a phone id");
            }
        }
        return out;
    }
}
