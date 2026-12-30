package dev.trunkline.mod.cell.web;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.mod.TrunklineConfig;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import dev.trunkline.mod.gui.phone.page.AppsView;
import dev.trunkline.mod.persist.Handle;
import dev.trunkline.mod.persist.Journal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

/** Installed apps and their notices against a pretend site which checks what the phone signs. */
class WebAppsTest {
    private static final String HOST = "shop.craft";
    private static final UUID PHONE = new UUID(1, 2);

    private static final class Disk implements Handle {
        WebApps apps;
        CompoundTag stored;
        boolean writes = true;
        int forced;

        @Override
        public void markDirty() {
        }

        @Override
        public boolean writeNow() {
            if (!writes) return false;
            forced++;
            stored = apps.snapshot();
            return true;
        }

        @Override
        public CompoundTag load() {
            return stored;
        }

        @Override
        public boolean delete() {
            return false;
        }

        @Override
        public Journal journal() {
            return null;
        }
    }

    private record Sent(String path, Map<?, ?> body) {
    }

    /** The site: answers by path. */
    private static final class Site implements NotifyTransport {
        String owner = "aa";
        String manifest = "{\"manifest\":1,\"name\":\"Shop\",\"version\":\"1\",\"icon\":\"/i.nfp\","
                + "\"start\":\"/app\",\"permissions\":[\"notify\"]}";
        final List<Sent> sent = new ArrayList<>();
        final List<Map<String, Object>> notices = new ArrayList<>();
        final List<byte[]> wakes = new ArrayList<>();
        String refuse;
        boolean down;
        byte[] key;
        long acked;

        @Override
        public Call open(String host, String method, String path, byte[] body, int max, Predicate<String> proven) {
            var trusted = proven.test(owner);
            var message = body == null ? null : parse(body);
            if (trusted) sent.add(new Sent(path, message));
            var reply = !trusted || down ? null : answer(path, message);
            var error = !trusted ? "new_owner" : down ? "timeout" : null;
            return new Call() {
                @Override
                public void tick(long now) {
                }

                @Override
                public boolean done() {
                    return true;
                }

                @Override
                public int status() {
                    return reply == null ? 0 : refuse != null && path.startsWith("/.trunkline") ? 403 : 200;
                }

                @Override
                public byte[] body() {
                    return reply;
                }

                @Override
                public String error() {
                    return error;
                }

                @Override
                public void close() {
                }
            };
        }

        private static Map<?, ?> parse(byte[] body) {
            try {
                return (Map<?, ?>) Json.parse(body, 8192);
            } catch (Json.JsonException e) {
                throw new AssertionError(e);
            }
        }

        private byte[] answer(String path, Map<?, ?> message) {
            if (path.equals(Manifest.PATH)) return manifest.getBytes(StandardCharsets.UTF_8);
            if (path.equals("/i.nfp")) return "01\n10\n".getBytes(StandardCharsets.UTF_8);
            // The start page, which the phone keeps.
            if (message == null && !path.startsWith("/.trunkline")) {
                return "<title>Shop</title><h1>Open</h1>".getBytes(StandardCharsets.UTF_8);
            }
            var out = new LinkedHashMap<String, Object>();
            if (refuse != null) {
                out.put("ok", false);
                out.put("code", refuse);
                return Json.writeBytes(out);
            }
            out.put("ok", true);
            if (path.endsWith("/subscribe") && !message.containsKey("link")) {
                var code = message.containsKey("code") ? (String) message.get("code") : "";
                key = Crypto.fromHex((String) message.get("key"));
                assertTrue(verified("subscribe", 0, code + "\n" + message.get("key"), (String) message.get("sig")));
                out.put("link", "linklink1");
            } else {
                long counter = ((Number) message.get("counter")).longValue();
                var op = path.substring(path.lastIndexOf('/') + 1);
                assertTrue(verified(op, counter, (String) message.get("body"), (String) message.get("sig")), op);
                if (op.equals("pending")) {
                    var body = parse(((String) message.get("body")).getBytes(StandardCharsets.UTF_8));
                    acked = ((Number) body.get("ack")).longValue();
                    out.put("notices", notices.stream()
                            .filter(n -> ((Number) n.get("seq")).longValue() > acked).limit(8).toList());
                }
            }
            return Json.writeBytes(out);
        }

        private boolean verified(String op, long counter, String body, String signature) {
            var text = "trunkline-notify-v1\n" + HOST + "\n" + op + "\n" + counter + "\n" + body;
            return Crypto.ed25519Verify(key, text.getBytes(StandardCharsets.UTF_8), Crypto.fromHex(signature));
        }

        void notice(long seq, String title) {
            var n = new LinkedHashMap<String, Object>();
            n.put("seq", seq);
            n.put("title", title);
            n.put("body", "");
            n.put("path", "/n");
            n.put("at", System.currentTimeMillis());
            n.put("expires", System.currentTimeMillis() + 60_000);
            notices.add(n);
        }

        @Override
        public byte[] wake() {
            return wakes.isEmpty() ? null : wakes.removeFirst();
        }

        @Override
        public void close() {
        }
    }

    private final TrunklineConfig.Web config = new TrunklineConfig.Web();
    private final Disk disk = new Disk();
    private final Site site = new Site();
    private final List<String> chimes = new ArrayList<>();
    private boolean room = true;
    private long now;

    private WebApps apps() {
        BooleanSupplier admits = () -> room;
        var apps = new WebApps(config, disk, admits, System::currentTimeMillis);
        disk.apps = apps;
        return apps;
    }

    private NotifyClient client(WebApps apps) {
        return new NotifyClient(apps, PHONE, site, (phone, appId, app, title) -> chimes.add(title), new Random(3));
    }

    private void run(NotifyClient client, int ticks) {
        for (int i = 0; i < ticks; i++) client.tick(++now);
    }

    private static void act(WebApps apps, AppsAction action) {
        apps.act(null, PHONE, null, action);
    }

    private static AppsView view(WebApps apps) {
        return apps.view(null, PHONE, true);
    }

    private static boolean notifies(AppsView.App app) {
        return switch (app) {
            case AppsView.App(var id, var name, var host, var icon, var on, var muted, var unread, var owner,
                    var asks, var allowed, var calls, var texts) -> on;
        };
    }

    private String install(WebApps apps, NotifyClient client) {
        act(apps, new AppsAction.Look("https://" + HOST + "/page"));
        run(client, 5);
        assertEquals(HOST, view(apps).offer().host());
        act(apps, new AppsAction.Take(HOST, true));
        run(client, 400);
        return view(apps).apps().getFirst().id();
    }

    @Test
    void installingSubscribesAndOpensOnTheSite() {
        var apps = apps();
        var client = client(apps);
        var id = install(apps, client);
        var app = view(apps).apps().getFirst();
        assertEquals("Shop", app.name());
        assertEquals("01\n10\n", app.icon());
        assertTrue(notifies(app));
        assertEquals("https://" + HOST + "/app", apps.act(null, PHONE, null, new AppsAction.Open(id)));
        assertTrue(site.sent.stream().anyMatch(s -> s.path().endsWith("/subscribe")));
        assertTrue(site.sent.stream().anyMatch(s -> s.path().endsWith("/pending")));
    }

    @Test
    void aStoreLearnsTheHoldersAnswerToItsOwnOfferAndAFailedInstallNothing() {
        var apps = apps();
        var client = client(apps);
        var store = "https://store.craft/list";
        act(apps, new AppsAction.Look(store, HOST, "/back?x=1"));
        run(client, 5);
        assertEquals("store.craft", view(apps).offer().from());
        assertFalse(view(apps).offer().installed());
        var offered = apps.offered(PHONE);
        assertEquals("https://store.craft/back?x=1&installed=1", WebApps.storeReturn(offered, store, true));
        assertEquals("https://store.craft/back?x=1&installed=0", WebApps.storeReturn(offered, store, false));
        assertNull(WebApps.storeReturn(offered, "https://store.craft/other", true), "the holder left the page");
        room = false;
        assertEquals("storage_full", assertThrows(NetException.class,
                () -> act(apps, new AppsAction.Take(HOST, false))).code);
        assertTrue(view(apps).apps().isEmpty());
        room = true;
        act(apps, new AppsAction.Take(HOST, false));
        assertNull(apps.offered(PHONE), "nothing is left to report");
        assertEquals(HOST, apps.installed(PHONE, HOST).host());
    }

    @Test
    void theAppsKeyIsKeptWhileTheAppIs() {
        var apps = apps();
        var client = client(apps);
        var id = install(apps, client);
        var key = apps.key(PHONE, id);
        act(apps, new AppsAction.Set(id, false, false));
        run(client, 500);
        assertArrayEquals(key, apps.key(PHONE, id), "notices off keeps it");
        apps.dropKeys(PHONE);
        assertFalse(Arrays.equals(key, apps.key(PHONE, id)), "a reset makes another");
    }

    @Test
    void appsComeOnlyFromSecurePagesAndAreBounded() {
        var apps = apps();
        for (var page : new String[] { "http://shop.craft/", "https://shop.craft:8443/", "https://10.0.0.1/", "x y" }) {
            assertEquals("invalid", assertThrows(NetException.class,
                    () -> act(apps, new AppsAction.Look(page)), page).code);
        }
        config.maxAppsPerPhone = 0;
        var client = client(apps);
        act(apps, new AppsAction.Look("https://" + HOST + "/"));
        run(client, 5);
        assertEquals("limit", assertThrows(NetException.class,
                () -> act(apps, new AppsAction.Take(HOST, false))).code);
        config.maxAppsPerPhone = 1;
        room = false;
        assertEquals("storage_full", assertThrows(NetException.class,
                () -> act(apps, new AppsAction.Take(HOST, false))).code);
    }

    @Test
    void noticesAreStoredThenAcknowledged() {
        var apps = apps();
        var client = client(apps);
        install(apps, client);
        site.notice(100, "Ready");
        site.wakes.add("{\"v\":1,\"notify\":\"linklink1\"}".getBytes(StandardCharsets.UTF_8));
        run(client, 500);
        assertEquals(1, apps.unread(PHONE));
        assertEquals(List.of("Ready"), chimes);
        assertEquals(100, site.acked, "acknowledged once it was on the disk");
        assertEquals(1, disk.forced);
        var notice = view(apps).notices().getFirst();
        assertEquals("https://" + HOST + "/n",
                apps.act(null, PHONE, null, new AppsAction.OpenNotice(notice.key())));
        assertEquals(0, apps.unread(PHONE));
    }

    @Test
    void whatCannotBeWrittenIsNotAcknowledged() {
        var apps = apps();
        var client = client(apps);
        install(apps, client);
        disk.writes = false;
        site.notice(100, "Ready");
        client.refresh();
        run(client, 1000);
        assertEquals(1, view(apps).notices().size(), "sent again and ignored");
        assertEquals(0, site.acked);
    }

    @Test
    void unreadNoticesAreNeverPushedOut() {
        var apps = apps();
        var client = client(apps);
        install(apps, client);
        for (int i = 1; i <= 12; i++) site.notice(i, "n" + i);
        client.refresh();
        run(client, 1000);
        assertEquals(WebApps.MAX_NOTICES_PER_APP, view(apps).notices().size());
        assertEquals(8, site.acked, "the rest stay at the site");
        apps.act(null, PHONE, null, new AppsAction.OpenNotice(view(apps).notices().getLast().key()));
        client.refresh();
        run(client, 1000);
        assertEquals(9, site.acked, "one read one made room for one");
    }

    @Test
    void aSiteWhichIsDownIsAskedLessAndLess() {
        var apps = apps();
        var client = client(apps);
        install(apps, client);
        site.down = true;
        site.sent.clear();
        run(client, 72_000);
        assertTrue(site.sent.size() >= 3 && site.sent.size() <= 9, "attempts in an hour: " + site.sent.size());
    }

    @Test
    void aNewOwnerInheritsNothing() {
        var apps = apps();
        var client = client(apps);
        var id = install(apps, client);
        assertFalse(apps.owner(PHONE, HOST, "aa"));
        site.notice(5, "Old");
        client.refresh();
        run(client, 500);
        site.owner = "bb";
        site.sent.clear();
        client.refresh();
        run(client, 500);
        var app = view(apps).apps().getFirst();
        assertTrue(app.newOwner());
        assertFalse(notifies(app));
        assertTrue(view(apps).notices().isEmpty());
        assertTrue(site.sent.isEmpty(), "nothing was said to the new owner");
        assertTrue(apps.owner(PHONE, HOST, "bb"), "the browser drops the cookies");
        assertFalse(apps.owner(PHONE, HOST, "bb"));
        assertEquals("revoked", assertThrows(NetException.class, () -> act(apps, new AppsAction.Open(id))).code);
        install(apps, client);
        assertFalse(view(apps).apps().getFirst().newOwner());
    }

    @Test
    void removingAnAppEndsItAndItsCookies() {
        var apps = apps();
        var client = client(apps);
        var id = install(apps, client);
        act(apps, new AppsAction.Remove(id));
        run(client, 5);
        assertTrue(view(apps).apps().isEmpty());
        assertTrue(site.sent.getLast().path().endsWith("/unsubscribe"));
        assertTrue(apps.owner(PHONE, HOST, "aa", false));
        assertFalse(apps.owner(PHONE, HOST, "aa", false));
    }

    @Test
    void anUnsubscribeWhichGetsNoAnswerIsSaidAgainAFewTimes() {
        var apps = apps();
        var client = client(apps);
        var id = install(apps, client);
        site.down = true;
        site.sent.clear();
        act(apps, new AppsAction.Remove(id));
        run(client, 20_000);
        assertEquals(NotifyClient.GOODBYE_TRIES,
                site.sent.stream().filter(s -> s.path().endsWith("/unsubscribe")).count());

        site.down = false;
        var again = install(apps, client);
        site.down = true;
        site.sent.clear();
        act(apps, new AppsAction.Remove(again));
        run(client, 5);
        site.down = false;
        run(client, 20_000);
        assertEquals(2, site.sent.stream().filter(s -> s.path().endsWith("/unsubscribe")).count(),
                "once more, and answered");
    }

    @Test
    void aRevokedSubscriptionLosesThePermission() {
        var apps = apps();
        var client = client(apps);
        install(apps, client);
        site.refuse = "revoked";
        client.refresh();
        run(client, 500);
        assertFalse(notifies(view(apps).apps().getFirst()));
        site.sent.clear();
        run(client, 20_000);
        assertTrue(site.sent.isEmpty());
    }

    @Test
    void appsAndNoticesAreSavedAndANewerFileIsLeftAlone() {
        var apps = apps();
        var client = client(apps);
        install(apps, client);
        site.notice(7, "Kept");
        client.refresh();
        run(client, 500);
        disk.stored = apps.snapshot();
        var again = apps();
        assertEquals(view(apps).apps(), view(again).apps());
        assertEquals(view(apps).notices(), view(again).notices());
        disk.stored.putLong("v", AppStore.VERSION + 1);
        var newer = apps();
        assertTrue(view(newer).apps().isEmpty());
        assertEquals("denied", assertThrows(NetException.class,
                () -> act(newer, new AppsAction.Look("https://" + HOST + "/"))).code);
    }

    @Test
    void onlySoManyFetchesStartInATick() {
        var apps = apps();
        for (int i = 0; i < config.phoneFetchesPerTick; i++) assertTrue(apps.takeFetch(1));
        assertFalse(apps.takeFetch(1));
        assertTrue(apps.takeFetch(2));
    }

    @Test
    void manifestsFromStrangersAreChecked() {
        for (var bad : new String[] { "", "[]", "{\"manifest\":2,\"name\":\"a\"}", "{\"manifest\":1}",
                "{\"manifest\":1,\"name\":\"a\",\"start\":\"//evil.craft/\"}",
                "{\"manifest\":1,\"name\":\"a\",\"icon\":\"http://evil.craft/i\"}",
                "{\"manifest\":1,\"name\":\"" + "a".repeat(25) + "\"}" }) {
            assertEquals("invalid", assertThrows(NetException.class,
                    () -> Manifest.parse(bad.getBytes(StandardCharsets.UTF_8)), bad).code, bad);
        }
        var extra = Manifest.parse("{\"manifest\":1,\"name\":\"a\",\"permissions\":[\"camera\"]}"
                .getBytes(StandardCharsets.UTF_8));
        assertFalse(extra.wantsNotify());
        assertTrue(extra.unsupported());
        assertEquals("/", extra.start());
        assertEquals("", Manifest.icon("0".repeat(17).getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void appLinksExistOnlyOnSecurePages() {
        var html = "<a href=\"trunkline:install\">Install</a><a href=\"trunkline:notify?code=abcd2345\">Notices</a>";
        var secure = HtmlParser.parse(html, WebUrl.parse("https://shop.craft/"));
        assertEquals(List.of("trunkline:install", "trunkline:notify?code=ABCD2345"), secure.blocks().stream()
                .flatMap(b -> b.spans().stream()).map(s -> s.link()).filter(l -> l != null).toList());
        var plain = HtmlParser.parse(html, WebUrl.parse("http://shop.craft/"));
        assertTrue(plain.blocks().stream().flatMap(b -> b.spans().stream()).allMatch(s -> s.link() == null));
    }

    @Test
    void cookiesOfAHostCanBeDropped() {
        var jar = new CookieJar();
        jar.store("shop.craft", "a=1", 10, true);
        jar.store("bank.craft", "b=1", 10, true);
        assertTrue(jar.holds("shop.craft"));
        jar.removeHost("shop.craft");
        assertNull(jar.header("shop.craft", "/", 10, true));
        assertEquals("b=1", jar.header("bank.craft", "/", 10, true));
    }

    // ---- the tools an app gets ----

    private void asksForEverything() {
        site.manifest = "{\"manifest\":1,\"name\":\"Shop\",\"start\":\"/app\","
                + "\"permissions\":[\"calls\",\"texts\",\"contacts\",\"notices\"]}";
    }

    @Test
    void anAppGetsWhatWasSwitchedOnAndASwitchHoldsAtOnce() {
        asksForEverything();
        var apps = apps();
        var client = client(apps);
        var id = install(apps, client);
        assertEquals(PhoneTools.ALL, apps.access(PHONE, HOST, "aa"));
        // Attack: the page stays open while the permission is taken away.
        act(apps, new AppsAction.Allow(id, PhoneTools.TEXTS, false));
        assertEquals(PhoneTools.CALLS | PhoneTools.CONTACTS, apps.access(PHONE, HOST, "aa"));
        assertEquals(-1, apps.access(PHONE, "other.craft", "aa"), "a page which is not installed");
        assertEquals(-1, apps.access(PHONE, HOST, ""), "a page in the open");
    }

    @Test
    void aSiteWithANewOwnerHasNoPermissionUntilAgreedAgain() {
        asksForEverything();
        var apps = apps();
        var client = client(apps);
        var id = install(apps, client);
        apps.store(PHONE, id, "note", "mine", false);
        // Attack: the site changes hands and its new owner's page asks as before.
        assertEquals(-1, apps.access(PHONE, HOST, "bb"));
        apps.owner(PHONE, HOST, "bb");
        assertEquals(-1, apps.access(PHONE, HOST, "bb"));
        assertEquals(-1, apps.access(PHONE, HOST, "aa"));
        assertNull(apps.kept(PHONE, "https://" + HOST + "/app"));
        assertThrows(NetException.class, () -> apps.store(PHONE, id, "note", "theirs", false));
    }

    @Test
    void storageIsBoundedAndATenthOfAHundredTextsIsEnough() {
        var apps = apps();
        var client = client(apps);
        var id = install(apps, client);
        apps.store(PHONE, id, "n", "one", true);
        apps.store(PHONE, id, "n", "two", true);
        assertEquals("two", apps.stored(PHONE, id, "n").getFirst().get("text"));
        apps.store(PHONE, id, "n", "only", false);
        assertEquals(1, apps.stored(PHONE, id, "n").size());
        assertEquals("limit", assertThrows(NetException.class,
                () -> apps.store(PHONE, id, "big", "x".repeat(17_000), false)).code);
        for (int i = 0; i < 10; i++) apps.takeText(PHONE, id);
        assertEquals("rate_limited", assertThrows(NetException.class, () -> apps.takeText(PHONE, id)).code);
    }

    @Test
    void theStartPageIsKeptAndTheSettingsAreSaved() {
        asksForEverything();
        var apps = apps();
        var client = client(apps);
        var id = install(apps, client);
        var kept = apps.kept(PHONE, "https://" + HOST + "/app");
        assertEquals("aa", kept.key());
        act(apps, new AppsAction.Default(id, "texts", true));
        apps.store(PHONE, id, "n", "one", true);
        disk.writeNow();
        var again = apps();
        assertEquals(id, again.defaultApp(PHONE, "texts"));
        assertEquals("", again.defaultApp(PHONE, "calls"));
        assertEquals("one", again.stored(PHONE, id, "n").getFirst().get("text"));
        assertEquals(PhoneTools.ALL, again.access(PHONE, HOST, "aa"));
        assertArrayEquals(kept.html(), again.kept(PHONE, kept.url()).html());
        act(again, new AppsAction.Remove(id));
        assertEquals("", again.defaultApp(PHONE, "texts"));
        assertNull(again.kept(PHONE, kept.url()));
    }

    @Test
    void anAppASimOffersIsInstalledOnlyOnTheTap() {
        asksForEverything();
        var apps = apps();
        var client = client(apps);
        site.down = true;
        apps.suggest(PHONE, List.of(HOST, "not a host"));
        run(client, 50);
        assertEquals("", view(apps).sim().getFirst().name(), "without a signal the offer waits");
        act(apps, new AppsAction.TakeSim());
        assertTrue(view(apps).apps().isEmpty());
        site.down = false;
        client.refresh();
        run(client, 50);
        assertEquals("Shop", view(apps).sim().getFirst().name());
        assertEquals(PhoneTools.ALL, view(apps).sim().getFirst().asks());
        assertTrue(view(apps).apps().isEmpty(), "looking is not installing");
        act(apps, new AppsAction.TakeSim());
        assertEquals("Shop", view(apps).apps().getFirst().name());
        assertTrue(view(apps).sim().isEmpty());
    }
}
