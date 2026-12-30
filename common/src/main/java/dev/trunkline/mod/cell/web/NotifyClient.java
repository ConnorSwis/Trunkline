package dev.trunkline.mod.cell.web;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.engine.Stats;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Fetches the notices of one carried phone from the sites it subscribed at: after a wake datagram, on joining a
 * network, on opening the list, and on a slow deadline. It also fetches the manifest of an app being looked at and
 * makes and ends subscriptions. One fetch at a time for each phone; a phone without apps costs nothing. One
 * instance for each live phone. Server thread only.
 *
 * <p>Owner: webapps (internet contract section 8); created and ticked by the phone.
 */
public final class NotifyClient {
    /** A new notice of an app which is not muted: chime and banner. */
    public interface Listener {
        void notice(UUID phone, String appId, String app, String title);
    }

    static final String PREFIX = "trunkline-notify-v1";
    private static final String PATH = "/.trunkline/notify/";
    static final int TIMEOUT = 200;
    static final int MAX_REPLY = 8192;
    static final int MAX_PER_REPLY = 8;
    /** No app is asked twice within this. */
    static final int MIN_GAP = 40;
    /** Wakes are spread over this, so that a broadcast does not bring every phone at once. */
    static final int WAKE_SPREAD = 100;
    private static final int RETRY = 1200;
    private static final int RETRY_MAX = 36_000;
    private static final int FOLLOW_UP = 120;
    static final int GOODBYE_TRIES = 3;
    private static final int CHIME_GAP = 1200;
    private static final long MAX_LIFE_MILLIS = 7L * 86_400_000 + 60_000;

    private static final class Sched {
        long due;
        long asked = Long.MIN_VALUE / 2;
        long chimed = Long.MIN_VALUE / 2;
        int failures;
    }

    private enum Kind {
        MANIFEST, ICON, REREAD, REREAD_ICON, DOCUMENT, GOODBYE, SUBSCRIBE, ACCOUNT, PENDING
    }

    private static final class Job {
        final Kind kind;
        NotifyTransport.Call call;
        long deadline;
        String app;
        String host;
        /** The key this job may talk to; for a manifest, the one which was proven. */
        String keyHash = "";
        WebApps.Look look;
        WebApps.Goodbye goodbye;
        byte[] seed;
        /** A manifest read again, while its picture is fetched. */
        Manifest manifest;

        Job(Kind kind) {
            this.kind = kind;
        }
    }

    private final WebApps apps;
    private final UUID phone;
    private final Listener listener;
    private final NotifyTransport transport;
    private final Random random;
    private final Map<String, Sched> scheds = new HashMap<>();
    private Job job;
    private boolean refresh;
    private boolean closed;
    private int goodbyeTries;
    private long simDue = Long.MIN_VALUE;
    private long goodbyeDue = Long.MIN_VALUE;

    public NotifyClient(WebApps apps, UUID phone, HostStack host, Listener listener) {
        this(apps, phone, new NotifyTransport.OfHost(host, new SecureRandom(), apps.keys()), listener,
                new SecureRandom());
    }

    NotifyClient(WebApps apps, UUID phone, NotifyTransport transport, Listener listener, Random random) {
        this.apps = apps;
        this.phone = phone;
        this.transport = transport;
        this.listener = listener;
        this.random = random;
    }

    /** The phone joined a network or its screen opened the list. */
    public void refresh() {
        refresh = true;
    }

    public void close() {
        closed = true;
        if (job != null && job.call != null) job.call.close();
        job = null;
        transport.close();
    }

    /** Once a tick while the phone is on; returns at once when nothing is due. */
    public void tick(long now) {
        if (closed) return;
        if (!apps.enabled()) {
            abandon();
            return;
        }
        var state = apps.state(phone);
        if (state != null && state.apps.values().stream().anyMatch(a -> !a.link.isEmpty())) wakes(state, now);
        if (refresh) {
            refresh = false;
            simDue = now;
            for (var sched : scheds.values()) {
                sched.failures = 0;
                sched.due = Math.min(sched.due, Math.max(sched.asked + MIN_GAP, now + random.nextInt(MIN_GAP)));
            }
        }
        if (job != null) {
            run(now);
            return;
        }
        try {
            start(state, now);
        } catch (NetException e) {
            failed(job, now);
            job = null;
        }
    }

    private void abandon() {
        if (job != null && job.call != null) job.call.close();
        job = null;
    }

    private void wakes(AppStore.Phone state, long now) {
        for (int i = 0; i < 8; i++) {
            var data = transport.wake();
            if (data == null) return;
            try {
                if (!(Json.parse(data, 256) instanceof Map<?, ?> message)
                        || !(message.get("notify") instanceof String link)) continue;
                for (var app : state.apps.values()) {
                    if (link.isEmpty() || !app.link.equals(link)) continue;
                    var sched = sched(app.id, now);
                    sched.due = Math.min(sched.due,
                            Math.max(sched.asked + MIN_GAP, now + random.nextInt(WAKE_SPREAD)));
                }
            } catch (Json.JsonException | NumberFormatException e) {
                // Anyone can send anything here.
            }
        }
    }

    private Sched sched(String app, long now) {
        return scheds.computeIfAbsent(app, key -> {
            var sched = new Sched();
            // A phone which just came online asks within a few seconds, not all at once.
            sched.due = now + 20 + random.nextInt(WAKE_SPREAD);
            return sched;
        });
    }

    private void start(AppStore.Phone state, long now) {
        var look = apps.look(phone);
        if (look != null && look.manifest == null) {
            if (!apps.takeFetch(now)) return;
            job = new Job(Kind.MANIFEST);
            job.look = look;
            job.host = look.host;
            var proven = job;
            open(now, "GET", Manifest.PATH, null, Manifest.MAX_BYTES, hash -> {
                proven.keyHash = hash;
                return true;
            });
            return;
        }
        if (now >= simDue) {
            var offered = apps.simLook(phone);
            if (offered != null) {
                if (!apps.takeFetch(now)) return;
                job = new Job(Kind.MANIFEST);
                job.look = offered;
                job.host = offered.host;
                var proven = job;
                open(now, "GET", Manifest.PATH, null, Manifest.MAX_BYTES, hash -> {
                    proven.keyHash = hash;
                    return true;
                });
                return;
            }
        }
        var goodbye = apps.goodbye(phone);
        if (goodbye != null && now >= goodbyeDue) {
            // Before other work, and not held back by the budget.
            apps.takeFetch(now);
            job = new Job(Kind.GOODBYE);
            job.goodbye = goodbye;
            job.host = goodbye.host();
            job.keyHash = goodbye.keyHash();
            var body = envelope(goodbye.host(), "unsubscribe", goodbye.link(), goodbye.seed(), goodbye.counter(), "{}");
            open(now, "POST", PATH + "unsubscribe", body, MAX_REPLY, job.keyHash::equals);
            return;
        }
        if (state == null) {
            scheds.clear();
            return;
        }
        var old = apps.reread(phone);
        if (old != null) {
            apps.takeFetch(now);
            job = new Job(Kind.REREAD);
            job.app = old.id;
            job.host = old.host;
            job.keyHash = old.keyHash;
            open(now, "GET", Manifest.PATH, null, Manifest.MAX_BYTES, job.keyHash::equals);
            return;
        }
        var fetched = apps.document(phone);
        if (fetched != null) {
            apps.takeFetch(now);
            job = new Job(Kind.DOCUMENT);
            job.app = fetched.id;
            job.host = fetched.host;
            job.keyHash = fetched.keyHash;
            open(now, "GET", fetched.start, null, AppStore.MAX_DOCUMENT, job.keyHash::equals);
            return;
        }
        scheds.keySet().removeIf(id -> !state.apps.containsKey(id));
        AppStore.App next = null;
        Sched best = null;
        Kind kind = null;
        for (var app : state.apps.values()) {
            var wanted = wanted(app);
            if (wanted == null) continue;
            var sched = sched(app.id, now);
            // A code is typed by a person who is waiting.
            if (wanted == Kind.ACCOUNT && sched.failures == 0) sched.due = Math.min(sched.due, sched.asked + MIN_GAP);
            if (sched.due <= now && (best == null || sched.due < best.due)) {
                next = app;
                best = sched;
                kind = wanted;
            }
        }
        if (next == null || !apps.takeFetch(now)) return;
        best.asked = now;
        job = new Job(kind);
        job.app = next.id;
        job.host = next.host;
        job.keyHash = next.keyHash;
        byte[] body;
        String op;
        if (kind == Kind.SUBSCRIBE) {
            // The app's one key, the same which signs what the holder confirms.
            job.seed = apps.key(next);
            var code = apps.code(phone, next.id);
            var key = Crypto.toHex(dev.trunkline.mod.cell.approve.ConfirmClient.publicKey(job.seed));
            var message = new LinkedHashMap<String, Object>();
            if (code != null) message.put("code", code);
            message.put("key", key);
            message.put("sig", sign(job.seed, next.host, "subscribe", 0, (code == null ? "" : code) + "\n" + key));
            body = Json.writeBytes(message);
            op = "subscribe";
        } else if (kind == Kind.ACCOUNT) {
            var inner = new LinkedHashMap<String, Object>();
            inner.put("code", apps.code(phone, next.id));
            body = envelope(next.host, "subscribe", next.link, next.seed, apps.nextCounter(next),
                    new String(Json.writeBytes(inner), StandardCharsets.UTF_8));
            op = "subscribe";
        } else {
            var inner = new LinkedHashMap<String, Object>();
            inner.put("ack", apps.acknowledge(next, now));
            body = envelope(next.host, "pending", next.link, next.seed, apps.nextCounter(next),
                    new String(Json.writeBytes(inner), StandardCharsets.UTF_8));
            op = "pending";
            Stats.shared().count("web.notice_fetches", 1);
        }
        open(now, "POST", PATH + op, body, MAX_REPLY, job.keyHash::equals);
    }

    private Kind wanted(AppStore.App app) {
        if (app.newOwner) return null;
        if (app.link.isEmpty()) return app.notify ? Kind.SUBSCRIBE : null;
        if (apps.code(phone, app.id) != null) return Kind.ACCOUNT;
        return app.notify ? Kind.PENDING : null;
    }

    private void open(long now, String method, String path, byte[] body, int max,
            Predicate<String> proven) {
        job.deadline = now + TIMEOUT;
        job.call = transport.open(job.host, method, path, body, max, proven);
    }

    private static String sign(byte[] seed, String host, String op, long counter, String body) {
        var text = PREFIX + "\n" + host + "\n" + op + "\n" + counter + "\n" + body;
        return Crypto.toHex(Crypto.ed25519Sign(seed, text.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] envelope(String host, String op, String link, byte[] seed, long counter, String body) {
        var out = new LinkedHashMap<String, Object>();
        out.put("link", link);
        out.put("counter", counter);
        out.put("body", body);
        out.put("sig", sign(seed, host, op, counter, body));
        return Json.writeBytes(out);
    }

    private void run(long now) {
        var running = job;
        running.call.tick(now);
        if (!running.call.done() && now < running.deadline) return;
        job = null;
        var error = running.call.done() ? running.call.error() : "timeout";
        int status = running.call.done() ? running.call.status() : 0;
        var body = running.call.done() ? running.call.body() : null;
        running.call.close();
        if ("new_owner".equals(error)) {
            newOwner(running, now);
            return;
        }
        switch (running.kind) {
            case MANIFEST -> manifest(running, error, status, body, now);
            case ICON -> {
                if (error == null && status == 200) running.look.icon = Manifest.icon(body);
                apps.looked(phone, running.look);
            }
            case REREAD, REREAD_ICON -> reread(running, error, status, body, now);
            case DOCUMENT -> {
                if (error == null && status == 200 && body != null) apps.keep(phone, running.app, body);
            }
            // Any answer of the site's ends it; only one which did not come is asked for again.
            case GOODBYE -> {
                if (error == null) saidGoodbye(running.goodbye);
                else failed(running, now);
            }
            default -> notices(running, error == null ? reply(body) : null, status, now);
        }
    }

    /** A look the person asked for is given up and said; what a SIM offers is asked for again later. */
    private void giveUp(WebApps.Look look, String problem, long now) {
        if (apps.look(phone) == look) apps.lookFailed(phone, look, problem);
        else simDue = now + RETRY;
    }

    private void saidGoodbye(WebApps.Goodbye goodbye) {
        apps.goodbyeDone(phone, goodbye);
        goodbyeTries = 0;
        goodbyeDue = Long.MIN_VALUE;
    }

    private void newOwner(Job running, long now) {
        if (running.kind == Kind.GOODBYE) {
            // Nothing is said to a new owner.
            saidGoodbye(running.goodbye);
        } else if (running.kind == Kind.ICON) {
            giveUp(running.look, "The site changed hands. Try again.", now);
        } else if (running.app != null) {
            var app = apps.find(phone, running.app);
            // The key just proven is not this app's: it is flagged; the browser drops the cookies on its next visit.
            if (app != null) apps.flagNewOwner(phone, app.host, "");
        }
    }

    private void manifest(Job running, String error, int status, byte[] body, long now) {
        var look = running.look;
        if (!apps.looking(phone, look)) return;
        if (error != null || status != 200) {
            // A SIM's offer waits for a signal and is asked again later.

            giveUp(look, status == 404 || status == 200 ? "That site is not an app."
                    : "The site could not be reached.", now);
            return;
        }
        try {
            var manifest = Manifest.parse(body);
            look.keyHash = running.keyHash;
            look.manifest = manifest;
            if (manifest.icon().isEmpty()) {
                apps.looked(phone, look);
                return;
            }
            job = new Job(Kind.ICON);
            job.look = look;
            job.host = look.host;
            job.keyHash = look.keyHash;
            open(now, "GET", manifest.icon(), null, Manifest.MAX_ICON_BYTES, job.keyHash::equals);
        } catch (NetException e) {
            job = null;
            if (look.manifest == null) giveUp(look, "That site is not an app this phone can use.", now);
            else apps.looked(phone, look);
        }
    }

    /** A failure leaves the app as it is: the next day reads it again. */
    private void reread(Job running, String error, int status, byte[] body, long now) {
        boolean ok = error == null && status == 200;
        if (running.kind == Kind.REREAD_ICON) {
            apps.reread(phone, running.app, running.manifest, ok ? Manifest.icon(body) : "");
            return;
        }
        if (!ok) return;
        try {
            var manifest = Manifest.parse(body);
            if (manifest.icon().isEmpty()) {
                apps.reread(phone, running.app, manifest, "");
                return;
            }
            job = new Job(Kind.REREAD_ICON);
            job.app = running.app;
            job.host = running.host;
            job.keyHash = running.keyHash;
            job.manifest = manifest;
            open(now, "GET", manifest.icon(), null, Manifest.MAX_ICON_BYTES, job.keyHash::equals);
        } catch (NetException e) {
            job = null;
        }
    }

    private static Map<?, ?> reply(byte[] body) {
        if (body == null) return null;
        try {
            return Json.parse(body, MAX_REPLY) instanceof Map<?, ?> map ? map : null;
        } catch (Json.JsonException | NumberFormatException e) {
            return null;
        }
    }

    private void notices(Job running, Map<?, ?> reply, int status, long now) {
        var app = apps.find(phone, running.app);
        if (app == null && running.kind != Kind.SUBSCRIBE) return;
        boolean ok = reply != null && status == 200 && Boolean.TRUE.equals(reply.get("ok"));
        var code = reply != null && reply.get("code") instanceof String text ? text : "";
        var sched = sched(running.app, now);
        if (!ok) {
            if (code.equals("code")) {
                apps.codeDone(phone, running.app, "That code no longer works. Get a new one from the site.");
                // A new subscription is still made, without the account.
                sched.due = now + FOLLOW_UP;
            } else if (code.equals("revoked") && running.kind != Kind.SUBSCRIBE) {
                apps.revoked(phone, running.app);
            } else {
                if (code.equals("limit")) apps.problem(phone, "The site has no room for more phones.");
                failed(running, now);
            }
            return;
        }
        sched.failures = 0;
        sched.due = now + poll();
        switch (running.kind) {
            case SUBSCRIBE -> {
                if (!(reply.get("link") instanceof String link) || !link.matches("[A-Za-z0-9_-]{8,64}")) {
                    failed(running, now);
                    return;
                }
                if (apps.code(phone, running.app) != null) apps.codeDone(phone, running.app, "");
                apps.linked(phone, running.app, running.host, running.keyHash, link, running.seed);
                sched.due = now + MIN_GAP;
            }
            case ACCOUNT -> {
                apps.codeDone(phone, running.app, "");
                sched.due = now + MIN_GAP;
            }
            default -> {
                var fresh = apps.deliver(phone, running.app, parse(reply.get("notices")));
                if (fresh.isEmpty()) return;
                // Soon again: to acknowledge, so the site has room, and for any which did not fit in the reply.
                sched.due = now + FOLLOW_UP;
                var current = apps.find(phone, running.app);
                if (current != null && !current.muted && now - sched.chimed >= CHIME_GAP) {
                    sched.chimed = now;
                    listener.notice(phone, running.app, current.name, fresh.getLast());
                }
            }
        }
    }

    private long poll() {
        int poll = apps.pollTicks();
        return poll - poll / 10 + random.nextInt(poll / 5 + 1);
    }

    /** 1, 2, 4, up to 30 minutes, spread a little. */
    private void failed(Job running, long now) {
        if (running == null) return;
        if (running.goodbye != null) {
            if (++goodbyeTries >= GOODBYE_TRIES) saidGoodbye(running.goodbye);
            else goodbyeDue = now + (long) RETRY * goodbyeTries;
            return;
        }
        if (running.look != null) {
            giveUp(running.look, "The site could not be reached.", now);
            return;
        }
        if (running.app == null) return;
        var sched = sched(running.app, now);
        sched.failures = Math.min(sched.failures + 1, 16);
        long wait = Math.min(RETRY_MAX, (long) RETRY << Math.min(sched.failures - 1, 5));
        sched.due = now + Math.min(RETRY_MAX, wait - wait / 5 + random.nextInt((int) (wait * 2 / 5) + 1));
        // A code lasts five minutes: after three tries it is given up.
        if (sched.failures >= 3 && apps.code(phone, running.app) != null) {
            apps.codeDone(phone, running.app, "The site could not be reached.");
        }
    }

    static List<WebApps.Incoming> parse(Object value) {
        var out = new ArrayList<WebApps.Incoming>();
        if (!(value instanceof List<?> list)) return out;
        long time = System.currentTimeMillis();
        for (var entry : list) {
            if (out.size() >= MAX_PER_REPLY) break;
            if (!(entry instanceof Map<?, ?> map) || !(map.get("seq") instanceof Number seq)
                    || !(map.get("expires") instanceof Number expires)) {
                continue;
            }
            var title = Manifest.text(map.get("title"), 1, 40);
            var body = map.get("body") == null ? "" : Manifest.text(map.get("body"), 0, 120);
            var path = map.get("path") == null || "".equals(map.get("path")) ? "" : Manifest.path(map.get("path"));
            if (title == null || body == null || path == null || seq.longValue() <= 0) continue;
            long at = map.get("at") instanceof Number number ? number.longValue() : time;
            out.add(new WebApps.Incoming(seq.longValue(), title, body, path, at,
                    Math.min(expires.longValue(), time + MAX_LIFE_MILLIS)));
        }
        return out;
    }
}
