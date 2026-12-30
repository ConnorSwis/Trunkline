package dev.trunkline.mod.cell.web;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.Stats;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.mod.TrunklineConfig;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import dev.trunkline.mod.gui.phone.page.AppsView;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.TreeNbt;
import dev.trunkline.mod.persist.Handle;
import dev.trunkline.mod.persist.StorageClass;
import dev.trunkline.mod.persist.WorldStore;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * The installed web apps and stored notices of all phones ({@code data/trunkline/webapps.dat}). An app is one host
 * and the owner key seen at install; a new owner needs a new install. Server thread only.
 *
 * <p>Owner: webapps (internet contract section 8). The phone calls these; manifests, subscriptions and notices are
 * fetched by {@link NotifyClient}.
 */
public final class WebApps {
    static final int MAX_NOTICES_PER_APP = 8;
    static final int TEXTS_PER_MINUTE = 10;
    /** The page packets carry at most this many of anything. */
    private static final int LIST_LIMIT = 64;
    private static final int MAX_GOODBYES = 16;
    /** At most one forced write in this many ticks, so that notices never stall the server. */
    static final int SYNC_GAP = 100;

    /** A manifest being fetched or waiting for the holder's consent. Not saved. */
    static final class Look {
        final String host;
        /** The page which offered the app, and the path it wants opened after the answer; "" for none. */
        String from = "";
        String then = "";
        /** The manifest and its picture are here: the holder may be asked. */
        boolean ready;
        Manifest manifest;
        String icon = "";
        String keyHash = "";

        Look(String host) {
            this.host = host;
        }
    }

    /**
     * A subscription to end at its site; tried a few times. Not saved: one lost over a restart only leaves a
     * silent subscriber.
     */
    record Goodbye(String host, String keyHash, String link, byte[] seed, long counter) {
    }

    private static final class Session {
        Look look;
        String problem = "";
        final List<Goodbye> goodbyes = new ArrayList<>();
        /** The apps a SIM offered, as far as they have been looked at, by host. */
        final Map<String, Look> sim = new LinkedHashMap<>();
        /** Apps whose start page is to be fetched and kept. */
        final LinkedHashSet<String> documents = new LinkedHashSet<>();
        /** When each app last sent a text, for the limit of ten a minute. */
        final Map<String, ArrayDeque<Long>> texts = new HashMap<>();
        /** Apps whose manifest is to be read again, and when each was last read. */
        final LinkedHashSet<String> rereads = new LinkedHashSet<>();
        final Map<String, Long> read = new HashMap<>();
        /** Account codes waiting to be sent, by app id. */
        final Map<String, String> codes = new HashMap<>();
        long revision = 1;
    }

    private static WebApps current;

    private final MinecraftServer server;
    private final TrunklineConfig.Web config;
    private final LongSupplier clock;
    private final BooleanSupplier admitsNew;
    private final BooleanSupplier admitsNotices;
    /** Owner keys as the registry gave them, for the fetches of notices. */
    private final OwnerKeys keys = new OwnerKeys();
    private Handle handle;
    private Map<UUID, AppStore.Phone> phones = new java.util.LinkedHashMap<>();
    private final Map<UUID, Session> sessions = new HashMap<>();
    /** True while the stored file cannot be used: apps are off and nothing is written. */
    private boolean unusable;
    private long lastSync = Long.MIN_VALUE / 2;
    /** A write for an acknowledgement is under way. */
    private boolean syncing;
    private long fetchTick = Long.MIN_VALUE;
    private int fetches;

    private WebApps(MinecraftServer server) {
        this.server = server;
        var network = NetworkService.current();
        this.config = network != null ? network.config().web : new TrunklineConfig.Web();
        this.clock = System::currentTimeMillis;
        var store = WorldStore.get(server);
        this.admitsNew = () -> store.admits(StorageClass.OWNED_NEW);
        this.admitsNotices = () -> store.admits(StorageClass.DISPOSABLE);
        open(store.register("webapps", this::snapshot));
        Stats.shared().register("webapps", this::gauges);
    }

    /** For tests: no server, the given store. */
    WebApps(TrunklineConfig.Web config, Handle handle, BooleanSupplier admits, LongSupplier clock) {
        this.server = null;
        this.config = config;
        this.clock = clock;
        this.admitsNew = admits;
        this.admitsNotices = admits;
        open(handle);
    }

    private void open(Handle stored) {
        this.handle = stored;
        try {
            var tag = stored.load();
            if (tag != null) phones = AppStore.load(TreeNbt.read(tag));
        } catch (RuntimeException e) {
            // Unreadable, newer or damaged: kept as it is.
            unusable = true;
            TrunklineMod.LOG.error("Trunkline: webapps.dat cannot be used and has been left untouched. Web apps are "
                    + "off.", e);
        }
    }

    CompoundTag snapshot() {
        return TreeNbt.write(AppStore.save(phones));
    }

    private List<Stats.Gauge> gauges() {
        int apps = 0;
        int notices = 0;
        for (var phone : phones.values()) {
            apps += phone.apps.size();
            notices += phone.notices.size();
        }
        return List.of(new Stats.Gauge("apps", apps, (long) maxApps() * Math.max(1, phones.size()), "count"),
                new Stats.Gauge("notices", notices, config.maxNoticesPerWorld, "count"));
    }

    public static WebApps get(MinecraftServer server) {
        if (current == null || current.server != server) current = new WebApps(server);
        return current;
    }

    public static void stop(MinecraftServer server) {
        if (current != null && current.server == server) {
            Stats.shared().unregister("webapps");
            current = null;
        }
    }

    // ---- what the phone asks ----

    /** The Apps page. {@code listOpen} asks for the notices themselves as well. */
    public AppsView view(ServerPlayer player, UUID phone, boolean listOpen) {
        if (!enabled()) {
            return new AppsView(List.of(), List.of(), AppsView.Offer.NONE, 0,
                    unusable ? "Web apps cannot be used in this world." : "Web apps are off on this server.");
        }
        var session = sessions.get(phone);
        var state = phones.get(phone);
        var apps = new ArrayList<AppsView.App>();
        var notices = new ArrayList<AppsView.Notice>();
        if (state != null) {
            for (var app : state.apps.values()) {
                if (apps.size() >= LIST_LIMIT) break;
                apps.add(new AppsView.App(app.id, app.name, app.host, app.icon, app.notify, app.muted,
                        (int) state.notices.stream().filter(n -> !n.read() && n.app().equals(app.id)).count(),
                        app.newOwner, app.asks, app.allowed, app.id.equals(state.callsApp),
                        app.id.equals(state.textsApp)));
            }
            if (listOpen) {
                for (var n : state.notices.reversed()) {
                    if (notices.size() >= LIST_LIMIT) break;
                    notices.add(new AppsView.Notice(n.key(), n.app(), n.title(), n.body(), n.path(), n.at()));
                }
            }
        }
        var offer = AppsView.Offer.NONE;
        var problem = session == null ? "" : session.problem;
        var look = session == null ? null : session.look;
        if (look != null && look.ready) {
            var from = WebUrl.parse(look.from);
            offer = new AppsView.Offer(look.host, look.manifest.name(), look.manifest.wantsNotify(), look.icon,
                    from == null ? look.host : from.host(), appOf(phone, look.host) != null, look.manifest.asks());
            if (look.manifest.unsupported()) problem = "This app also asks for things this phone does not offer.";
        } else if (look != null) {
            problem = "Looking at " + look.host + "...";
        }
        var sim = new ArrayList<AppsView.Offer>();
        if (state != null) {
            for (var host : state.offered) {
                var seen = session == null ? null : session.sim.get(host);
                sim.add(seen != null && seen.ready
                        ? new AppsView.Offer(host, seen.manifest.name(), seen.manifest.wantsNotify(), seen.icon, "",
                                appOf(phone, host) != null, seen.manifest.asks())
                        : new AppsView.Offer(host, "", false, "", "", false, 0));
            }
        }
        return new AppsView(apps, notices, offer, unread(phone), problem, sim);
    }

    /**
     * A click on the Apps page. {@code host} is the phone's host, for fetching. The result is an address the
     * phone's browser is to show now ({@code Open}, {@code OpenNotice}), or null. The caller has checked that the
     * page of a {@code Look} or {@code Link} is the one on screen.
     */
    public String act(ServerPlayer player, UUID phone, HostStack host, AppsAction action) {
        if (unusable) throw new NetException("denied", "Web apps cannot be used in this world.");
        if (!config.appsEnabled) throw new NetException("denied", "Web apps are off on this server.");
        var session = session(phone);
        session.problem = "";
        try {
            return switch (action) {
                case AppsAction.Look look -> {
                    var page = origin(look.page()).host();
                    var wanted = look.app().isEmpty() ? page : look.app();
                    if (!PhoneLink.isAppHost(wanted) || !look.then().isEmpty() && Manifest.path(look.then()) == null) {
                        throw new NetException("invalid", "that is not the address of an app");
                    }
                    session.look = new Look(wanted);
                    session.look.from = look.page();
                    session.look.then = look.then();
                    yield null;
                }
                case AppsAction.Take(var target, var wanted, var allow) -> {
                    take(phone, target, wanted, allow);
                    yield null;
                }
                case AppsAction.Allow(var id, var permission, var on) -> {
                    allow(phone, id, permission, on);
                    yield null;
                }
                case AppsAction.Default(var id, var kind, var on) -> {
                    setDefault(phone, id, kind, on);
                    yield null;
                }
                case AppsAction.TakeSim ignored -> {
                    takeSim(phone);
                    yield null;
                }
                case AppsAction.DismissSim ignored -> {
                    var state = phones.get(phone);
                    if (state != null) state.offered.clear();
                    session.sim.clear();
                    dirty();
                    yield null;
                }
                case AppsAction.Dismiss ignored -> {
                    session.look = null;
                    yield null;
                }
                case AppsAction.Open open -> {
                    var app = app(phone, open.id());
                    if (app.newOwner) throw newOwner();
                    opened(phone, app);
                    if (app.document.length == 0) session.documents.add(app.id);
                    yield "https://" + app.host + app.start;
                }
                case AppsAction.Set(var id, var wanted, var muted) -> {
                    set(phone, id, wanted, muted);
                    yield null;
                }
                case AppsAction.Remove remove -> {
                    remove(phone, remove.id());
                    yield null;
                }
                case AppsAction.OpenNotice open -> openNotice(phone, open.key());
                case AppsAction.ClearNotice clear -> {
                    var state = phones.get(phone);
                    if (state != null && state.notices.removeIf(n -> clear.key() == 0 || n.key() == clear.key())) {
                        dirty();
                    }
                    yield null;
                }
                case AppsAction.Link link -> {
                    link(phone, link.page(), link.code());
                    yield null;
                }
            };
        } finally {
            session.revision++;
        }
    }

    // ---- what the store page and confirm ask ----

    /** An offer waiting for the holder's answer: the app, the page which offered it and its "then" path. */
    public record Offered(String host, String from, String then) {
    }

    /** Null while there is nothing to answer. */
    public Offered offered(UUID phone) {
        var look = look(phone);
        return look == null || !look.ready ? null : new Offered(look.host, look.from, look.then);
    }

    /**
     * The address to open after the holder's answer to an offer, or null: only if the page which offered it is still
     * {@code shown}, so that a store learns nothing it did not ask about.
     */
    public static String storeReturn(Offered offer, String shown, boolean installed) {
        if (offer == null || offer.then().isEmpty() || !offer.from().equals(shown)) return null;
        var from = WebUrl.parse(offer.from());
        return "https://" + from.host() + offer.then() + (offer.then().indexOf('?') < 0 ? '?' : '&')
                + "installed=" + (installed ? 1 : 0);
    }

    /** An installed app as confirm and the full screen see it. */
    public record Installed(String id, String name, String host, String keyHash, boolean newOwner) {
    }

    /** Null if no app of this host is installed, or apps are off. */
    public Installed installed(UUID phone, String host) {
        var app = enabled() ? appOf(phone, host) : null;
        return app == null ? null : new Installed(app.id, app.name, app.host, app.keyHash, app.newOwner);
    }

    /** The app's own key, made now if it has none. The caller signs with it and passes it on to nobody. */
    public byte[] key(UUID phone, String id) {
        var app = find(phone, id);
        if (app == null) throw new NetException("not_found", "That app is not installed.");
        return key(app).clone();
    }

    byte[] key(AppStore.App app) {
        if (app.seed.length != 32) {
            app.seed = Crypto.ed25519KeyPair().privateSeed();
            dirty();
        }
        return app.seed;
    }

    /** Destroys every app's key, for a forgotten PIN. Subscriptions are ended and made again with new keys. */
    public void dropKeys(UUID phone) {
        var state = phones.get(phone);
        if (state == null) return;
        var session = session(phone);
        for (var app : state.apps.values()) {
            goodbye(session, app);
            app.unsubscribe();
            app.seed = new byte[0];
        }
        session.revision++;
        dirty();
    }

    private void opened(UUID phone, AppStore.App app) {
        var session = session(phone);
        var last = session.read.get(app.id);
        long now = clock.getAsLong();
        if (last != null && now - last < 86_400_000) return;
        session.read.put(app.id, now);
        session.rereads.add(app.id);
        session.documents.add(app.id);
    }

    /** The next app whose manifest is to be read again, or null. */
    AppStore.App reread(UUID phone) {
        var session = sessions.get(phone);
        if (session == null) return null;
        for (var i = session.rereads.iterator(); i.hasNext();) {
            var app = find(phone, i.next());
            i.remove();
            if (app != null && !app.newOwner) return app;
        }
        return null;
    }

    /**
     * The manifest of an installed app, read again: name, picture and start change silently, and a new permission is
     * asked for.
     */
    void reread(UUID phone, String id, Manifest manifest, String icon) {
        var app = find(phone, id);
        if (app == null || app.newOwner) return;
        app.name = manifest.name();
        app.version = manifest.version();
        app.start = manifest.start();
        if (!icon.isEmpty() || manifest.icon().isEmpty()) app.icon = icon;
        var session = session(phone);
        // What is no longer asked for goes at once; what is new is asked of the holder.
        boolean more = (manifest.asks() & ~app.asks) != 0;
        app.asks &= manifest.asks();
        app.allowed &= app.asks;
        if ((more || manifest.wantsNotify() && !app.mayNotify) && session.look == null) {
            var look = new Look(app.host);
            look.manifest = manifest;
            look.icon = app.icon;
            look.keyHash = app.keyHash;
            look.ready = true;
            session.look = look;
        } else if (!manifest.wantsNotify() && app.mayNotify) {
            app.mayNotify = false;
            notices(app, session, false);
        }
        session.revision++;
        dirty();
    }

    public long revision(UUID phone) {
        var session = sessions.get(phone);
        return session == null ? 0 : session.revision;
    }

    public int unread(UUID phone) {
        var state = phones.get(phone);
        return state == null || !enabled() ? 0 : (int) state.notices.stream().filter(n -> !n.read()).count();
    }

    /**
     * The owner key proven for a secure host: apps and secure cookies of another key are dropped. Returns true if
     * something was dropped, so that the browser drops the host's cookies too.
     */
    public boolean owner(UUID phone, String host, String keyHash) {
        return owner(phone, host, keyHash, true);
    }

    /**
     * As {@link #owner(UUID, String, String)}; with {@code remember} false (the phone holds no cookie of this host
     * yet) a host not seen before is not noted.
     */
    public boolean owner(UUID phone, String host, String keyHash, boolean remember) {
        if (unusable) return false;
        boolean dropped = flagNewOwner(phone, host, keyHash);
        var state = phones.get(phone);
        var known = state == null ? null : state.hosts.get(host);
        if (known == null && !remember) return dropped;
        state = state != null ? state : phones.computeIfAbsent(phone, key -> new AppStore.Phone());
        dropped |= known != null && !known.equals(keyHash);
        note(state, host, keyHash);
        if (!keyHash.equals(known)) dirty();
        return dropped;
    }

    /** The phone was reset. Its subscriptions stay silent at their sites until those reclaim the room. */
    public void forget(UUID phone) {
        var session = sessions.get(phone);
        if (session != null) {
            session.look = null;
            session.sim.clear();
            session.documents.clear();
            session.texts.clear();
            session.problem = "";
            session.goodbyes.clear();
            session.codes.clear();
            session.rereads.clear();
            session.read.clear();
            session.revision++;
        }
        if (phones.remove(phone) != null) dirty();
    }

    /** Whether a new fetch of a phone may start in this tick; {@code web.phoneFetchesPerTick} for the server. */
    public boolean takeFetch(long now) {
        if (now != fetchTick) {
            fetchTick = now;
            fetches = 0;
        }
        if (fetches >= Math.max(1, config.phoneFetchesPerTick)) return false;
        fetches++;
        return true;
    }

    // ---- the actions ----

    private static NetException newOwner() {
        return new NetException("revoked", "This site has a new owner. Install it again.");
    }

    /** A page an app can come from: https, port 443. */
    private static WebUrl origin(String page) {
        var url = WebUrl.parse(page);
        if (url == null || !url.secure() || url.port() != 443 || url.host().matches("[0-9.]+")
                || OwnerKeys.domain(url.host()) == null) {
            throw new NetException("invalid", "Apps come only from secure pages.");
        }
        return url;
    }

    private AppStore.App app(UUID phone, String id) {
        var state = phones.get(phone);
        var app = state == null ? null : state.apps.get(id);
        if (app == null) throw new NetException("not_found", "That app is not installed.");
        return app;
    }

    private AppStore.App appOf(UUID phone, String host) {
        var state = phones.get(phone);
        if (state == null) return null;
        return state.apps.values().stream().filter(a -> a.host.equals(host)).findFirst().orElse(null);
    }

    private int maxApps() {
        return Math.max(0, Math.min(LIST_LIMIT, config.maxAppsPerPhone));
    }

    private void take(UUID phone, String host, boolean notify, int allow) {
        var session = session(phone);
        var look = session.look;
        if (look == null || look.manifest == null || !look.host.equals(host)) {
            throw new NetException("expired", "That offer is gone. Look at the site again.");
        }
        install(phone, look, notify, allow);
        session.look = null;
    }

    private void install(UUID phone, Look look, boolean notify, int allow) {
        var session = session(phone);
        var host = look.host;
        var old = appOf(phone, host);
        var state = phones.get(phone);
        if (old == null) {
            if (state != null && state.apps.size() >= maxApps() || maxApps() == 0) {
                throw new NetException("limit", "Remove an app first.");
            }
            if (!admitsNew.getAsBoolean()) {
                throw new NetException("storage_full", "The server is low on disk space.");
            }
        }
        state = state != null ? state : phones.computeIfAbsent(phone, key -> new AppStore.Phone());
        boolean sameOwner = old != null && !old.newOwner && old.keyHash.equals(look.keyHash);
        var app = sameOwner ? old : new AppStore.App();
        if (!sameOwner) {
            if (old != null) drop(state, session, old);
            app.id = Integer.toString(state.nextApp++);
            app.host = host;
            app.keyHash = look.keyHash;
            state.apps.put(app.id, app);
        }
        var manifest = look.manifest;
        app.name = manifest.name();
        app.version = manifest.version();
        app.icon = look.icon;
        app.start = manifest.start();
        app.mayNotify = manifest.wantsNotify();
        app.asks = manifest.asks();
        app.allowed = app.asks & allow;
        session.documents.add(app.id);
        key(app);
        notices(app, session, notify && app.mayNotify);
        // An older note of another key stays, so that the next visit drops the cookies made for it.
        if (!state.hosts.containsKey(host)) note(state, host, look.keyHash);
        state.offered.remove(host);
        session.sim.remove(host);
        dirty();
    }

    // ---- what a SIM offers ----

    /** A SIM's apps wait here until they have been looked at and the holder says Install. */
    public void suggest(UUID phone, List<String> hosts) {
        if (!enabled()) return;
        var wanted = hosts.stream().filter(h -> PhoneLink.isAppHost(h) && appOf(phone, h) == null)
                .limit(AppStore.MAX_SIM_APPS).toList();
        if (wanted.isEmpty()) return;
        var state = phones.computeIfAbsent(phone, key -> new AppStore.Phone());
        state.offered.clear();
        state.offered.addAll(wanted);
        var session = session(phone);
        session.sim.clear();
        session.revision++;
        dirty();
    }

    private void takeSim(UUID phone) {
        var session = session(phone);
        for (var look : List.copyOf(session.sim.values())) {
            if (look.ready) install(phone, look, look.manifest.wantsNotify(), PhoneTools.ALL);
        }
    }

    /** The next offered app to look at, or null. */
    Look simLook(UUID phone) {
        var state = phones.get(phone);
        if (state == null || state.offered.isEmpty()) return null;
        var session = session(phone);
        for (var host : state.offered) {
            var look = session.sim.computeIfAbsent(host, Look::new);
            if (!look.ready) return look;
        }
        return null;
    }

    boolean looking(UUID phone, Look look) {
        var session = sessions.get(phone);
        return session != null && (session.look == look || session.sim.get(look.host) == look);
    }

    // ---- permissions, storage, the kept page ----

    /**
     * The permissions of the installed app at {@code host} whose site has proven {@code key}, or -1 if there is none:
     * no app, another owner, or apps off. Read at each use, so that a switch turned off holds at once.
     */
    public int access(UUID phone, String host, String key) {
        var app = enabled() ? appOf(phone, host) : null;
        return app == null || app.newOwner || key == null || key.isEmpty() || !app.keyHash.equals(key) ? -1
                : app.allowed;
    }

    private void allow(UUID phone, String id, int permission, boolean on) {
        var app = app(phone, id);
        int bit = permission & PhoneTools.ALL;
        if (on && (app.newOwner || (app.asks & bit) != bit)) {
            throw new NetException("denied", "This app does not ask for that.");
        }
        app.allowed = on ? app.allowed | bit : app.allowed & ~bit;
        dirty();
    }

    private void setDefault(UUID phone, String id, String kind, boolean on) {
        var app = app(phone, id);
        var state = phones.get(phone);
        var value = on ? app.id : "";
        switch (kind) {
            case "calls" -> state.callsApp = value;
            case "texts" -> state.textsApp = value;
            default -> throw new NetException("invalid", "calls or texts");
        }
        dirty();
    }

    /** One of ten texts a minute for each app; the limits of the network are besides. */
    public void takeText(UUID phone, String id) {
        long now = clock.getAsLong();
        var times = session(phone).texts.computeIfAbsent(id, key -> new ArrayDeque<>());
        while (!times.isEmpty() && now - times.peek() >= 60_000) times.poll();
        if (times.size() >= TEXTS_PER_MINUTE) {
            throw new NetException("rate_limited", "This app has sent enough texts for a minute.");
        }
        times.add(now);
    }

    /** What an app keeps under {@code key}, newest first, for {@code <phone-list of="store">}. */
    public List<Map<String, String>> stored(UUID phone, String id, String key) {
        var app = find(phone, id);
        var out = new ArrayList<Map<String, String>>();
        if (app == null) return out;
        for (var e : app.store.reversed()) {
            if (!e.key().equals(key)) continue;
            out.add(PhoneFill.row("id", Integer.toString(e.id()), "text", e.value(), "value", e.value(), "key", key));
        }
        return out;
    }

    /** Sets the value of {@code key}, or with {@code add} puts one more beside it. An empty value adds nothing. */
    public void store(UUID phone, String id, String key, String value, boolean add) {
        var app = app(phone, id);
        if (app.newOwner) throw newOwner();
        if (key == null || key.isEmpty() || key.length() > 64 || value == null) {
            throw new NetException("invalid", "name what to keep");
        }
        var next = new ArrayList<>(app.store);
        if (!add) next.removeIf(e -> e.key().equals(key));
        if (!value.isEmpty()) next.add(new AppStore.Entry(app.nextEntry, key, value, clock.getAsLong()));
        long size = next.stream().mapToLong(e -> bytes(e.key()) + bytes(e.value())).sum();
        if (size > AppStore.MAX_STORE) throw new NetException("limit", "This app's storage is full.");
        if (!value.isEmpty()) app.nextEntry++;
        app.store.clear();
        app.store.addAll(next);
        dirty();
    }

    /** Removes one value of {@code key} by its id, or with id 0 all of them. */
    public void unstore(UUID phone, String id, String key, int entry) {
        var app = app(phone, id);
        if (app.store.removeIf(e -> e.key().equals(key) && (entry == 0 || e.id() == entry))) dirty();
    }

    private static int bytes(String text) {
        return text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    /** A start page to keep and the owner key it was fetched under. */
    public record Kept(String url, String key, byte[] html) {
    }

    /** The kept start page whose address is {@code url}, or null. */
    public Kept kept(UUID phone, String url) {
        var parsed = WebUrl.parse(url);
        var app = parsed == null || !enabled() ? null : appOf(phone, parsed.host());
        if (app == null || app.newOwner || app.document.length == 0) return null;
        var start = WebUrl.parse("https://" + app.host + app.start);
        return start != null && start.equals(parsed) ? new Kept(start.toString(), app.keyHash, app.document.clone())
                : null;
    }

    /** Keeps the start page: at most 64 KiB, and 256 KiB for all of a phone's apps. */
    void keep(UUID phone, String id, byte[] html) {
        var app = find(phone, id);
        if (app == null || app.newOwner || html.length > AppStore.MAX_DOCUMENT) return;
        long others = phones.get(phone).apps.values().stream().filter(a -> a != app)
                .mapToLong(a -> a.document.length).sum();
        if (others + html.length > AppStore.MAX_DOCUMENTS || java.util.Arrays.equals(app.document, html)) return;
        app.document = html.clone();
        dirty();
    }

    /** The next app whose start page is to be fetched, or null. */
    AppStore.App document(UUID phone) {
        var session = sessions.get(phone);
        if (session == null) return null;
        for (var i = session.documents.iterator(); i.hasNext();) {
            var app = find(phone, i.next());
            i.remove();
            if (app != null && !app.newOwner) return app;
        }
        return null;
    }

    /** The app opened for calls ("calls") or texts ("texts"), or "". */
    public String defaultApp(UUID phone, String kind) {
        var state = phones.get(phone);
        var id = state == null || !enabled() ? "" : kind.equals("calls") ? state.callsApp : state.textsApp;
        return !id.isEmpty() && state.apps.containsKey(id) ? id : "";
    }

    /** Switches the notices of an app; switching off ends the subscription. */
    private void notices(AppStore.App app, Session session, boolean on) {
        app.notify = on;
        if (!on) {
            goodbye(session, app);
            app.unsubscribe();
            session.codes.remove(app.id);
        }
    }

    private static void goodbye(Session session, AppStore.App app) {
        if (app.link.isEmpty() || session.goodbyes.size() >= MAX_GOODBYES) return;
        app.counter = Math.max(app.counter + 1, System.currentTimeMillis());
        session.goodbyes.add(new Goodbye(app.host, app.keyHash, app.link, app.seed, app.counter));
    }

    private void set(UUID phone, String id, boolean notify, boolean muted) {
        var app = app(phone, id);
        if (notify && app.newOwner) throw newOwner();
        if (notify && !app.mayNotify) throw new NetException("denied", "This app sends no notices.");
        app.muted = muted;
        if (app.notify != notify) notices(app, session(phone), notify);
        dirty();
    }

    private void remove(UUID phone, String id) {
        var app = app(phone, id);
        var state = phones.get(phone);
        drop(state, session(phone), app);
        // "" matches no key: the host's secure cookies go before the next request to it.
        note(state, app.host, "");
        dirty();
    }

    private void drop(AppStore.Phone state, Session session, AppStore.App app) {
        notices(app, session, false);
        state.apps.remove(app.id);
        state.notices.removeIf(n -> n.app().equals(app.id));
        if (state.callsApp.equals(app.id)) state.callsApp = "";
        if (state.textsApp.equals(app.id)) state.textsApp = "";
    }

    private String openNotice(UUID phone, int key) {
        var state = phones.get(phone);
        if (state != null) {
            for (int i = 0; i < state.notices.size(); i++) {
                var n = state.notices.get(i);
                if (n.key() != key) continue;
                if (!n.read()) {
                    state.notices.set(i, n.asRead());
                    dirty();
                }
                var app = state.apps.get(n.app());
                if (app == null || app.newOwner) return null;
                opened(phone, app);
                return "https://" + app.host + (n.path().isEmpty() ? app.start : n.path());
            }
        }
        throw new NetException("not_found", "That notice is gone.");
    }

    private void link(UUID phone, String page, String code) {
        var app = appOf(phone, origin(page).host());
        if (app == null) throw new NetException("not_found", "Install this app first.");
        if (app.newOwner) throw newOwner();
        if (!app.mayNotify) throw new NetException("denied", "This app sends no notices.");
        var text = code == null ? "" : code.strip().toUpperCase(java.util.Locale.ROOT);
        if (!text.matches("[A-Z0-9]{8}")) throw new NetException("invalid", "The code has 8 characters.");
        app.notify = true;
        session(phone).codes.put(app.id, text);
        dirty();
    }

    private static void note(AppStore.Phone state, String host, String keyHash) {
        state.hosts.remove(host);
        state.hosts.put(host, keyHash);
        while (state.hosts.size() > AppStore.MAX_HOSTS) state.hosts.remove(state.hosts.keySet().iterator().next());
    }

    // ---- what NotifyClient does ----

    OwnerKeys keys() {
        return keys;
    }

    boolean enabled() {
        return !unusable && config.appsEnabled;
    }

    int pollTicks() {
        return Math.max(30, config.noticePollSeconds) * 20;
    }

    private Session session(UUID phone) {
        return sessions.computeIfAbsent(phone, key -> new Session());
    }

    AppStore.Phone state(UUID phone) {
        return phones.get(phone);
    }

    AppStore.App find(UUID phone, String id) {
        var state = phones.get(phone);
        return state == null ? null : state.apps.get(id);
    }

    Look look(UUID phone) {
        var session = sessions.get(phone);
        return session == null ? null : session.look;
    }

    void looked(UUID phone, Look look) {
        look.ready = true;
        if (looking(phone, look)) session(phone).revision++;
    }

    void lookFailed(UUID phone, Look look, String problem) {
        if (look(phone) != look) return;
        var session = session(phone);
        session.look = null;
        session.problem = problem;
        session.revision++;
    }

    /** The next subscription to end; it stays until {@link #goodbyeDone}. */
    Goodbye goodbye(UUID phone) {
        var session = sessions.get(phone);
        return session == null || session.goodbyes.isEmpty() ? null : session.goodbyes.getFirst();
    }

    /** The site answered, or it is given up. */
    void goodbyeDone(UUID phone, Goodbye goodbye) {
        var session = sessions.get(phone);
        if (session != null) session.goodbyes.remove(goodbye);
    }

    String code(UUID phone, String app) {
        var session = sessions.get(phone);
        return session == null ? null : session.codes.get(app);
    }

    /** A code was used or refused. */
    void codeDone(UUID phone, String app, String problem) {
        var session = session(phone);
        session.codes.remove(app);
        session.problem = problem;
        session.revision++;
    }

    void problem(UUID phone, String problem) {
        var session = session(phone);
        if (session.problem.equals(problem)) return;
        session.problem = problem;
        session.revision++;
    }

    long nextCounter(AppStore.App app) {
        app.counter = Math.max(app.counter + 1, clock.getAsLong());
        return app.counter;
    }

    /** The site made the subscription; a link nobody wants any more is ended again. */
    void linked(UUID phone, String id, String host, String keyHash, String link, byte[] seed) {
        var app = find(phone, id);
        if (app == null || !app.notify || app.newOwner || !app.link.isEmpty() || !app.keyHash.equals(keyHash)) {
            var session = session(phone);
            if (session.goodbyes.size() < MAX_GOODBYES) {
                session.goodbyes.add(new Goodbye(host, keyHash, link, seed, clock.getAsLong()));
            }
            return;
        }
        app.link = link;
        app.seed = seed;
        app.seen = 0;
        app.acked = 0;
        dirty();
        session(phone).revision++;
    }

    /** The site ended the subscription. */
    void revoked(UUID phone, String id) {
        var app = find(phone, id);
        if (app == null) return;
        app.notify = false;
        app.unsubscribe();
        dirty();
        session(phone).revision++;
    }

    /** Flags the apps of this host which were installed under another owner key. */
    boolean flagNewOwner(UUID phone, String host, String keyHash) {
        var state = phones.get(phone);
        if (state == null) return false;
        boolean changed = false;
        for (var app : state.apps.values()) {
            if (app.newOwner || !app.host.equals(host) || app.keyHash.equals(keyHash)) continue;
            // Nothing is said to the new owner: the old subscription is simply forgotten.
            app.newOwner = true;
            app.notify = false;
            app.allowed = 0;
            app.document = new byte[0];
            app.unsubscribe();
            state.notices.removeIf(n -> n.app().equals(app.id));
            var session = session(phone);
            session.codes.remove(app.id);
            session.revision++;
            changed = true;
        }
        if (changed) dirty();
        return changed;
    }

    /**
     * The sequence number to acknowledge: only what is on disk. New notices are written first, at most once in
     * {@link #SYNC_GAP} ticks for the whole server, without the server thread waiting for the disk; until the
     * write is done the site sends them again and they are ignored.
     */
    long acknowledge(AppStore.App app, long now) {
        if (app.seen > app.acked && !syncing && now - lastSync >= SYNC_GAP) {
            lastSync = now;
            syncing = true;
            // What this write holds: only that much may be acknowledged when it is done.
            var written = new HashMap<AppStore.App, Long>();
            for (var state : phones.values()) state.apps.values().forEach(a -> written.put(a, a.seen));
            handle.writeBehind(ok -> {
                syncing = false;
                if (!ok) return;
                written.forEach((a, seen) -> {
                    // A subscription made anew meanwhile starts again from nothing.
                    if (a.seen >= seen && a.acked < seen) a.acked = seen;
                });
            });
        }
        return app.acked;
    }

    /** A notice as the site sent it, checked. */
    record Incoming(long seq, String title, String body, String path, long at, long expires) {
    }

    /**
     * Stores notices in sequence order and returns the titles of the new ones. It stops at the first one there is
     * no room for: that one and the later ones stay at the site.
     */
    List<String> deliver(UUID phone, String id, List<Incoming> incoming) {
        var app = find(phone, id);
        var titles = new ArrayList<String>();
        if (app == null || !app.notify) return titles;
        var state = phones.get(phone);
        var sorted = new ArrayList<>(incoming);
        sorted.sort(java.util.Comparator.comparingLong(Incoming::seq));
        long time = clock.getAsLong();
        boolean changed = false;
        for (var n : sorted) {
            if (n.seq() <= app.seen) continue;
            if (n.expires() > time) {
                if (!admitsNotices.getAsBoolean() || !makeRoom(state, id, time)) break;
                state.notices.add(new AppStore.Notice(state.nextKey++, id, n.seq(), n.title(), n.body(), n.path(),
                        n.at(), n.expires(), false));
                titles.add(n.title());
                Stats.shared().count("web.notices", 1);
            }
            app.seen = n.seq();
            changed = true;
        }
        if (changed) {
            dirty();
            session(phone).revision++;
        }
        return titles;
    }

    /** Room for one more notice of this app: read ones go first, then expired ones, never an unread live one. */
    private boolean makeRoom(AppStore.Phone state, String app, long time) {
        while (state.notices.stream().filter(n -> n.app().equals(app)).count() >= MAX_NOTICES_PER_APP) {
            var victim = victim(state.notices.stream().filter(n -> n.app().equals(app)).toList(), time);
            if (victim == null) return false;
            state.notices.remove(victim);
        }
        int perPhone = Math.max(0, Math.min(LIST_LIMIT, config.maxNoticesPerPhone));
        if (perPhone == 0) return false;
        while (state.notices.size() >= perPhone) {
            var victim = victim(state.notices, time);
            if (victim == null) return false;
            state.notices.remove(victim);
        }
        int total = 0;
        for (var other : phones.values()) total += other.notices.size();
        while (total >= config.maxNoticesPerWorld) {
            UUID holder = null;
            AppStore.Notice victim = null;
            for (var other : phones.entrySet()) {
                var candidate = victim(other.getValue().notices, time);
                if (candidate != null && (victim == null || rank(candidate, time) < rank(victim, time)
                        || rank(candidate, time) == rank(victim, time) && candidate.at() < victim.at())) {
                    holder = other.getKey();
                    victim = candidate;
                }
            }
            if (victim == null) return false;
            phones.get(holder).notices.remove(victim);
            var session = sessions.get(holder);
            if (session != null) session.revision++;
            total--;
        }
        return true;
    }

    private static int rank(AppStore.Notice n, long time) {
        return n.read() ? 0 : n.expires() <= time ? 1 : 2;
    }

    private static AppStore.Notice victim(List<AppStore.Notice> notices, long time) {
        AppStore.Notice out = null;
        for (var n : notices) {
            if (rank(n, time) == 2) continue;
            if (out == null || rank(n, time) < rank(out, time)) out = n;
        }
        return out;
    }

    private void dirty() {
        if (!unusable) handle.markDirty();
    }
}
