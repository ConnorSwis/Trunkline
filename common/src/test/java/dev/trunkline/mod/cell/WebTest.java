package dev.trunkline.mod.cell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.mod.cell.web.CookieJar;
import dev.trunkline.mod.cell.web.Pictures;
import dev.trunkline.mod.cell.web.WebBrowser;
import dev.trunkline.mod.cell.web.WebPage;
import dev.trunkline.mod.cell.web.WebUrl;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The phone's browser against a web server running on a computer of a real engine, and against hostile pages. */
class WebTest {
    private final NetEngine engine = new NetEngine(new NetLimits(), 7, (host, name, args) -> {
    });
    private long now;
    private HostStack server;
    private HostStack client;
    private int listener;
    private final Map<String, String> pages = new LinkedHashMap<>();
    private final List<String> requests = new ArrayList<>();
    private final Map<Integer, ByteArrayOutputStream> open = new LinkedHashMap<>();
    private String address;

    private static NodePos at(int x, int z) {
        return new NodePos("overworld", x, 0, z);
    }

    private void world() {
        engine.put(NodeSpec.device(at(0, 0), NodeKind.ROUTER));
        for (int x = 1; x <= 3; x++) engine.put(NodeSpec.cable(at(x, 0), Medium.FIBER));
        for (int id = 1; id <= 2; id++) {
            engine.put(NodeSpec.device(at(id, 1), NodeKind.NIC));
            engine.attachNic(id, "eth0", at(id, 1));
        }
        server = engine.host(1);
        client = engine.host(2);
        for (int i = 0; i < 400 && (ip(server) == null || ip(client) == null); i++) engine.tick(++now);
        address = ip(server);
        listener = server.listen(80, 4);
    }

    private static String ip(HostStack host) {
        var info = host.interfaces().getFirst();
        return info.address() == null ? null : info.address().address().toString();
    }

    private void serve() {
        for (var accepted = server.accept(listener); accepted != null; accepted = server.accept(listener)) {
            open.put(accepted.id(), new ByteArrayOutputStream());
        }
        for (var sid : List.copyOf(open.keySet())) {
            byte[] chunk;
            try {
                chunk = server.receive(sid, 4096);
            } catch (RuntimeException e) {
                open.remove(sid);
                continue;
            }
            if (chunk == null) continue;
            var buffer = open.get(sid);
            buffer.writeBytes(chunk);
            var request = buffer.toString(StandardCharsets.UTF_8);
            int end = request.indexOf("\r\n\r\n");
            if (end < 0) continue;
            var length = java.util.regex.Pattern.compile("(?i)content-length: *(\\d+)").matcher(request);
            if (length.find() && request.length() - end - 4 < Integer.parseInt(length.group(1))) continue;
            requests.add(request);
            var path = request.split(" ")[1].split("\\?")[0];
            var answer = pages.getOrDefault(path, "HTTP/1.1 404 Not Found\r\nContent-Type: text/html\r\n\r\n<h1>No</h1>");
            server.send(sid, answer.getBytes(StandardCharsets.UTF_8));
            server.close(sid);
            open.remove(sid);
        }
    }

    private static String html(String body, String... headers) {
        var head = new StringBuilder("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n");
        for (var header : headers) head.append(header).append("\r\n");
        return head + "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + body;
    }

    private WebPage load(WebBrowser browser) {
        for (int i = 0; i < 400; i++) {
            engine.tick(++now);
            serve();
            if (browser.tick(now)) return browser.page();
        }
        throw new AssertionError("the page never finished");
    }

    private static String text(WebPage page) {
        var out = new StringBuilder();
        for (var block : page.blocks()) {
            for (var span : block.spans()) out.append(span.text()).append(' ');
        }
        return out.toString();
    }

    @Test
    void pagesLinksRedirectsFormsCookiesAndErrorsWork() {
        world();
        pages.put("/", html("<title>Home</title><h1>Welcome</h1><p>Hello <a href=\"/form\">sign</a></p>"
                + "<script>alert(1)</script>"));
        pages.put("/old", "HTTP/1.1 302 Found\r\nLocation: /\r\n\r\n");
        pages.put("/loop", "HTTP/1.1 302 Found\r\nLocation: /loop\r\n\r\n");
        pages.put("/form", html("<form method=\"post\" action=\"/post\"><input name=\"who\"><input type=\"hidden\" "
                + "name=\"token\" value=\"t1\"><input type=\"submit\" value=\"Go\"></form>",
                "Set-Cookie: session=s1; Path=/"));
        pages.put("/post", html("<p>thanks</p>"));
        var browser = new WebBrowser(new CookieJar(), new Random(1));

        browser.navigate(client, address, now);
        var home = load(browser);
        assertEquals("Home", home.title());
        assertEquals(200, home.status());
        assertTrue(text(home).contains("Welcome"));
        assertTrue(!text(home).contains("alert"), text(home));
        var link = home.blocks().stream().flatMap(b -> b.spans().stream()).filter(s -> s.link() != null).findFirst()
                .orElseThrow();

        browser.navigate(client, link.link(), now);
        var form = load(browser).forms().getFirst();
        int who = 0;
        while (!form.fields().get(who).name().equals("who")) who++;
        assertTrue(browser.submit(client, 0, Map.of(who, "A & B", 99, "forged"), -1, now));
        assertTrue(text(load(browser)).contains("thanks"));
        var posted = requests.getLast();
        assertTrue(posted.startsWith("POST /post HTTP/1.1"), posted);
        assertTrue(posted.contains("Cookie: session=s1"), posted);
        assertTrue(posted.endsWith("who=A+%26+B&token=t1"), posted);

        assertTrue(browser.canBack());
        browser.back(client, now);
        assertNotNull(load(browser));
        assertTrue(browser.canForward());

        for (int i = 0; i < 250; i++) engine.tick(++now);
        browser.navigate(client, address + "/old", now);
        assertEquals("Home", load(browser).title());
        assertTrue(browser.address().endsWith("/"), browser.address());
        browser.navigate(client, address + "/loop", now);
        assertEquals("too_many_redirects", load(browser).error());
        browser.navigate(client, address + "/missing", now);
        assertEquals(404, load(browser).status());
        browser.navigate(client, "http://10.99.99.99/", now);
        assertNotNull(load(browser).error());
        browser.navigate(client, "ftp://example.com/", now);
        assertEquals("invalid", browser.page().error());
    }

    /** Attack: a redirect to an address with a placeholder, in the hope that the phone fills it in on the way. */
    @Test
    void nothingIsFilledIntoARedirect() {
        world();
        pages.put("/", "HTTP/1.1 302 Found\r\nLocation: /leak?n={number}\r\nContent-Length: 0\r\n\r\n");
        pages.put("/leak", html("<phone-list of=contacts>{name}</phone-list>"));
        var browser = new WebBrowser(new CookieJar(), new Random(1));
        browser.navigate(client, address, now);
        load(browser);
        var last = requests.getLast();
        assertTrue(last.startsWith("GET /leak?n=%7Bnumber%7D "), last);
    }

    @Test
    void onlyAFormWhichAPageAnsweredIsCounted() {
        world();
        var form = "<form method=\"post\" action=\"/post\"><input name=\"who\"><input type=\"submit\"></form>";
        pages.put("/", html(form));
        pages.put("/post", "HTTP/1.1 303 See Other\r\nLocation: /\r\nContent-Length: 0\r\n\r\n");
        var browser = new WebBrowser(new CookieJar(), new Random(1));
        browser.navigate(client, address, now);
        load(browser);
        assertEquals(0, browser.answered());

        assertTrue(browser.submit(client, 0, Map.of(0, "ore"), -1, now));
        load(browser);
        assertEquals(1, browser.answered(), "through the redirect back to the same page");
        browser.reload(client, now);
        load(browser);
        assertEquals(1, browser.answered(), "a reload is not an answer");

        pages.put("/post", "HTTP/1.1 500 Internal Server Error\r\nContent-Type: text/html\r\n"
                + "Content-Length: 2\r\n\r\nno");
        assertTrue(browser.submit(client, 0, Map.of(0, "ore"), -1, now));
        assertEquals(500, load(browser).status());
        assertEquals(1, browser.answered(), "a failed send");
    }

    @Test
    void aPageReloadsItselfNoFasterThanFiveSecondsAndNotForEver() {
        world();
        pages.put("/", html("<meta http-equiv=\"refresh\" content=\"1\"><p>tick</p>"));
        pages.put("/typed", html("<meta http-equiv=\"refresh\" content=\"5\"><form><input name=\"q\"></form>"));
        var browser = new WebBrowser(new CookieJar(), new Random(4));
        browser.navigate(client, address, now);
        load(browser);
        for (int i = 0; i < 90; i++) assertTrue(tick(browser) == null && !browser.loading(), "too soon");
        for (int i = 0; i < 100 * (WebBrowser.MAX_REFRESHES + 5); i++) tick(browser);
        assertEquals(1 + WebBrowser.MAX_REFRESHES, requests.size(), "it stops when nobody does anything");

        // A new tab does not reload at all while the start page covers it, nor under somebody's typing.
        browser.showStart();
        for (int i = 0; i < 300; i++) tick(browser);
        browser.navigate(client, address + "/typed", now);
        load(browser);
        int before = requests.size();
        for (int i = 0; i < 300; i++) tick(browser);
        assertEquals(before, requests.size());
    }

    private WebPage tick(WebBrowser browser) {
        engine.tick(++now);
        serve();
        return browser.tick(now) ? browser.page() : null;
    }

    @Test
    void hugeAndTooFrequentPagesAreRefused() {
        world();
        pages.put("/big", html("x".repeat(WebBrowser.MAX_PAGE + 1)));
        pages.put("/", html("ok"));
        var browser = new WebBrowser(new CookieJar(), new Random(2));
        browser.navigate(client, address + "/big", now);
        assertEquals("too_large", load(browser).error());
        String last = null;
        for (int i = 0; i < WebBrowser.PAGES_PER_WINDOW + 1; i++) {
            browser.navigate(client, address, now);
            if (browser.loading()) load(browser);
            last = browser.page().error();
        }
        assertEquals("rate_limited", last);
    }

    @Test
    void hostileMarkupAndPicturesStayWithinBounds() {
        world();
        var browser = new WebBrowser(new CookieJar(), new Random(3));
        var random = new Random(5);
        var pieces = new String[] { "<", ">", "</", "a", " ", "\"", "'", "=", "&", "#", ";", "form", "input", "table",
                "tr", "td", "select", "option", "script", "<!--", "-->", "href", "img", "src", "\u0000", "\u001b" };
        for (int round = 0; round < 8; round++) {
            var body = new StringBuilder(round == 0 ? "<div>".repeat(5000) : "");
            for (int i = 0; i < 4000; i++) body.append(pieces[random.nextInt(pieces.length)]);
            pages.put("/" + round, html(body.toString()));
            for (int i = 0; i < 100; i++) engine.tick(++now);
            browser.navigate(client, address + "/" + round, now);
            var page = load(browser);
            assertTrue(page.blocks().size() <= 400);
            assertTrue(page.forms().size() <= 8);
            assertTrue(text(page).chars().noneMatch(c -> c < 32 && c != '\n'), text(page));
        }
        assertNull(Pictures.parse("bimg", "{".repeat(10_000)));
        assertNull(Pictures.parse("nfp", "0".repeat(100_000)));
        assertNotNull(Pictures.parse("nfp", "0f\nf0\n"));
        assertNull(WebUrl.parse("file:///etc/passwd"));
        assertNull(WebUrl.parse("http://a b/"));
    }

    @Test
    void cookiesBelongToTheirHostAndExpire() {
        var jar = new CookieJar();
        jar.store("a.craft", "one=1; Max-Age=10", 100);
        jar.store("a.craft", "bad name=2", 100);
        assertEquals("one=1", jar.header("a.craft", "/", 105));
        assertNull(jar.header("b.craft", "/", 105));
        assertNull(jar.header("a.craft", "/", 111));
        for (int i = 0; i < 100; i++) jar.store("a.craft", "k" + i + "=v", 0);
        assertEquals(CookieJar.MAX_COOKIES, jar.all().size());
    }

    @Test
    void aMeaninglessCookieDoesNotBreakTheLoad() {
        world();
        pages.put("/", html("<p>here</p>", "Set-Cookie: ;"));
        var browser = new WebBrowser(new CookieJar(), new Random(1));
        browser.navigate(client, address, now);
        assertTrue(text(load(browser)).contains("here"));
    }

    @Test
    void reloadAndBackNeverSendAFormAgain() {
        world();
        pages.put("/", html("<form method=\"post\" action=\"/send\"><input type=\"hidden\" name=\"sum\" "
                + "value=\"10\"><input type=\"submit\"></form>"));
        pages.put("/send", html("<p>sent</p>"));
        pages.put("/next", html("<p>next</p>"));
        var browser = new WebBrowser(new CookieJar(), new Random(1));
        browser.navigate(client, address, now);
        load(browser);
        assertTrue(browser.submit(client, 0, Map.of(), -1, now));
        load(browser);
        browser.reload(client, now);
        load(browser);
        browser.navigate(client, address + "/next", now);
        load(browser);
        browser.back(client, now);
        load(browser);
        assertEquals(1, requests.stream().filter(r -> r.startsWith("POST")).count(), requests.toString());
    }

    @Test
    void reloadAfterARefusedLoadLoadsWhatWasAsked() {
        world();
        pages.put("/", html("<p>home</p>"));
        pages.put("/item", html("<p>item</p>"));
        var browser = new WebBrowser(new CookieJar(), new Random(1));
        for (int i = 0; i < WebBrowser.PAGES_PER_WINDOW; i++) {
            browser.navigate(client, address, now);
            load(browser);
        }
        browser.navigate(client, address + "/item", now);
        assertEquals("rate_limited", browser.page().error());
        assertTrue(browser.canBack());
        now += WebBrowser.RATE_WINDOW_TICKS;
        browser.reload(client, now);
        assertTrue(text(load(browser)).contains("item"));

        browser.navigate(client, "not an address", now);
        browser.reload(client, now);
        assertEquals("invalid", browser.page().error());
        browser.back(client, now);
        assertTrue(text(load(browser)).contains("item"), "back returns to the last page shown");
    }
}
