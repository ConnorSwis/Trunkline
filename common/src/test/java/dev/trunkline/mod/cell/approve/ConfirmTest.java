package dev.trunkline.mod.cell.approve;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.mod.cell.web.HtmlParser;
import dev.trunkline.mod.cell.web.NotifyTransport;
import dev.trunkline.mod.cell.web.PhoneLink;
import dev.trunkline.mod.cell.web.WebUrl;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/** Confirm on the phone and the links which open the phone's own screens. */
class ConfirmTest {
    private static final String ID = "0123456789abcdef0123456789abcdef";
    private static final String HOST = "bank.craft";

    /** The signed bytes are the same for the phone and for M/confirm.lua: one fixed vector, two copies. */
    @Test
    void theSignedBytesMatchTheSharedVector() throws IOException, Json.JsonException {
        Map<?, ?> vector;
        try (var in = ConfirmTest.class.getResourceAsStream("/confirm-vector.json")) {
            vector = (Map<?, ?>) Json.parse(in.readAllBytes(), 8192);
        }
        var seed = Crypto.fromHex((String) vector.get("seed"));
        var signed = ConfirmClient.signed((String) vector.get("host"), (String) vector.get("id"),
                (String) vector.get("answer"), ((Number) vector.get("expires")).longValue(),
                (String) vector.get("text"));
        assertEquals(vector.get("signed"), Crypto.toHex(signed));
        assertEquals(vector.get("key"), Crypto.toHex(ConfirmClient.publicKey(seed)));
        assertEquals(vector.get("sig"), Crypto.toHex(Crypto.ed25519Sign(seed, signed)));
    }

    @Test
    void eachPhoneLinkIsReadAndDecoded() {
        assertEquals(new PhoneLink(PhoneLink.Kind.TEL, "101", ""), PhoneLink.parse("tel:101"));
        assertEquals(new PhoneLink(PhoneLink.Kind.SMS, "101", "one two+&"),
                PhoneLink.parse("sms:101?body=one%20two+%26"));
        // The phone has no mail page: a mail link is no link of the phone's.
        assertNull(PhoneLink.parse("mailto:al@shop.craft?subject=Order%204&body=Hi"));
        assertEquals(new PhoneLink(PhoneLink.Kind.CONTACT, "101", "Al"),
                PhoneLink.parse("trunkline:contact?name=Al&number=101"));
        assertEquals(new PhoneLink(PhoneLink.Kind.INSTALL, "bank.craft", "/done?a=1"),
                PhoneLink.parse("trunkline:install?app=bank.craft&then=/done%3Fa%3D1"));
        assertEquals(new PhoneLink(PhoneLink.Kind.INSTALL, "", ""), PhoneLink.parse("trunkline:install"));
        assertEquals(new PhoneLink(PhoneLink.Kind.CONFIRM, ID, ""),
                PhoneLink.parse("trunkline:confirm?id=" + ID));
    }

    @Test
    void hostileLinksAreNotLinks() {
        for (var bad : new String[] { "tel:", "tel:abc def", "tel:101?x=1", "tel:ip:10.0.0.1", "tel:10%0A1",
                "sms:101?body=a%0Ab", "sms:101?body=%C2%A7c", "sms:101?body=%E2%80%AE", "sms:101?body=%zz",
                "sms:101?body=%C3", "mailto:nobody", "mailto:a@b.craft?subject=%00",
                "trunkline:contact", "trunkline:contact?number=no%20number",
                "trunkline:confirm?id=" + ID.substring(1), "trunkline:confirm?id=" + ID.toUpperCase(),
                "trunkline:confirm?id=" + ID + "&x=1", "trunkline:confirm?x=1&id=" + ID,
                "trunkline:install?app=10.0.0.1", "trunkline:install?app=BANK.craft",
                "trunkline:install?app=bank.craft&then=//evil.craft", "trunkline:install?app=bank.craft&then=http://e",
                "trunkline:install?then=%0A", "trunkline:link?code=ABCD2345", "trunkline:answer?yes" }) {
            assertNull(PhoneLink.parse(bad), bad);
        }
        var longBody = PhoneLink.parse("sms:101?body=" + "a".repeat(900));
        assertEquals(500, longBody.second().length(), "cut to what the field takes");
        var wide = PhoneLink.parse("sms:101?body=" + "%C3%A9".repeat(260)).second();
        assertEquals(250, wide.length(), "a text message is 500 bytes");
    }

    @Test
    void pagesNeverResolveAPhoneLinkAsAnAddressAndOnlySecurePagesAsk() {
        var html = "<a href=\"sms:101\">Text</a><a href=\"trunkline:confirm?id=" + ID + "\">Pay</a>"
                + "<a href=\"trunkline:install?app=bank.craft\">Get</a><a href=\"tel:bad number\">No</a>";
        assertEquals(List.of("sms:101", "trunkline:confirm?id=" + ID, "trunkline:install?app=bank.craft"),
                links(HtmlParser.parse(html, WebUrl.parse("https://shop.craft/"))));
        assertEquals(List.of("sms:101"), links(HtmlParser.parse(html, WebUrl.parse("http://shop.craft/"))));
    }

    @Test
    void linksInATableAreKept() {
        var page = HtmlParser.parse("<table><tr><td>Bank</td><td><a href=\"/get\">Get</a></td></tr></table>",
                WebUrl.parse("https://shop.craft/"));
        assertEquals(List.of("https://shop.craft/get"), links(page));
    }

    private static List<String> links(HtmlParser.Parsed page) {
        return page.blocks().stream().flatMap(b -> b.spans().stream()).map(s -> s.link()).filter(l -> l != null)
                .toList();
    }

    @Test
    void textWhichCouldMisleadIsRefused() {
        assertTrue(ConfirmClient.allowed("Pay 25 to shop.craft\nFrom: alex"));
        assertTrue(ConfirmClient.allowed("a".repeat(500)));
        assertTrue(ConfirmClient.allowed("a\n".repeat(11) + "a"));
        for (var bad : new String[] { "", "a".repeat(501), "a\n".repeat(12) + "a", "a\tb", "a\rb", "\u00A7cred",
                "a\u200Bb", "a\u202Eb", "a\u2028b", "a\u3164b", "a\uFE0Fb", "a\uD800b" }) {
            assertFalse(ConfirmClient.allowed(bad), bad);
        }
    }

    private record Sent(String method, String path, byte[] body) {
    }

    /** A site: replies with what the test sets, and sees what was sent. */
    private static final class Site implements NotifyTransport {
        String owner = "aa";
        Map<String, Object> reply = new LinkedHashMap<>();
        final List<Sent> sent = new ArrayList<>();

        @Override
        public Call open(String host, String method, String path, byte[] body, int max, Predicate<String> proven) {
            boolean trusted = proven.test(owner);
            if (trusted) sent.add(new Sent(method, path, body));
            var out = trusted ? Json.writeBytes(reply) : null;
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
                    return out == null ? 0 : 200;
                }

                @Override
                public byte[] body() {
                    return out;
                }

                @Override
                public String error() {
                    return trusted ? null : "new_owner";
                }

                @Override
                public void close() {
                }
            };
        }

        @Override
        public byte[] wake() {
            return null;
        }

        @Override
        public void close() {
        }

        void asks(String text, long expires) {
            reply = new LinkedHashMap<>(Map.of("ok", true, "v", 1, "id", ID, "text", text, "expires", expires));
        }
    }

    private final Site site = new Site();
    private long time = 1_000_000;
    private final ConfirmClient client = new ConfirmClient(site, () -> time);
    private final byte[] seed = new byte[32];

    private ConfirmClient.Question open() {
        client.open("app", "Bank", HOST, "aa", ID, 0);
        client.tick(1);
        return client.question();
    }

    @Test
    void theShownTextIsSignedOnceWithTheAnswer() throws Json.JsonException {
        site.asks("Pay 25", time + 60_000);
        assertEquals("ready", open().state());
        assertEquals("GET", site.sent.getFirst().method());
        assertNull(site.sent.getFirst().body());
        site.reply = new LinkedHashMap<>(Map.of("ok", true, "next", "/thanks"));
        client.answer(ID, true, seed, 2);
        assertEquals("answered", assertThrows(NetException.class, () -> client.answer(ID, false, seed, 2)).code);
        client.tick(3);
        assertEquals("done", client.question().state());
        assertEquals("/thanks", client.question().next());
        assertEquals(2, site.sent.size());
        var body = (Map<?, ?>) Json.parse(site.sent.getLast().body(), 4096);
        assertEquals("yes", body.get("answer"));
        var key = Crypto.fromHex((String) body.get("key"));
        assertArrayEquals(ConfirmClient.publicKey(seed), key);
        var signature = Crypto.fromHex((String) body.get("sig"));
        assertTrue(Crypto.ed25519Verify(key, ConfirmClient.signed(HOST, ID, "yes", time + 60_000, "Pay 25"),
                signature));
        // A site which changes its text afterwards holds no signature for it.
        assertFalse(Crypto.ed25519Verify(key, ConfirmClient.signed(HOST, ID, "yes", time + 60_000, "Pay 2500"),
                signature));
    }

    @Test
    void aSiteWithAnotherOwnerIsToldNothing() {
        site.asks("Pay 25", time + 60_000);
        site.owner = "bb";
        assertEquals("new_owner", open().code());
        assertTrue(site.sent.isEmpty());

        site.owner = "aa";
        assertEquals("ready", open().state());
        site.owner = "bb";
        client.answer(ID, true, seed, 2);
        client.tick(3);
        assertEquals("new_owner", client.question().code());
        assertEquals(1, site.sent.size(), "the answer never left");
    }

    @Test
    void nothingIsSentAfterCancelOrExpiry() {
        site.asks("Pay 25", time + 60_000);
        open();
        client.cancel();
        assertEquals("expired", assertThrows(NetException.class, () -> client.answer(ID, true, seed, 2)).code);
        open();
        time += 60_000;
        assertEquals("expired", assertThrows(NetException.class, () -> client.answer(ID, true, seed, 2)).code);
        assertTrue(client.tick(2));
        assertEquals("expired", client.question().code());
        assertTrue(site.sent.stream().allMatch(s -> s.method().equals("GET")));
    }

    @Test
    void aBadRequestIsNotShown() {
        site.asks("Pay 25", time + 700_000);
        assertEquals("invalid", open().code(), "waits too long");
        site.asks("Pay\u202E25", time + 60_000);
        assertEquals("invalid", open().code());
        site.asks("Pay 25", time);
        assertEquals("expired", open().code());
        site.asks("x".repeat(5000), time + 60_000);
        assertEquals("failed", open().state());
        site.reply = new LinkedHashMap<>(Map.of("ok", false, "code", "answered"));
        assertEquals("answered", open().code());
        site.reply = new LinkedHashMap<>(Map.of("page", "none"));
        assertEquals("not_a_service", open().code());
        assertEquals("invalid", assertThrows(NetException.class,
                () -> client.open("app", "Bank", HOST, "aa", "../" + ID, 0)).code);
    }

    @Test
    void theAnswerWordsAreTheOnlyOnesSigned() {
        var no = ConfirmClient.signed(HOST, ID, "no", 5, "t");
        assertEquals("trunkline-confirm-v1\n" + HOST + "\n" + ID + "\nno\n5\nt",
                new String(no, StandardCharsets.UTF_8));
    }
}
