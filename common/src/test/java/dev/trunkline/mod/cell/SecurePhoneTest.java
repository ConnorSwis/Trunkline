package dev.trunkline.mod.cell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.persist.Tree;
import dev.trunkline.mod.cell.web.CookieJar;
import dev.trunkline.mod.cell.web.HtmlParser;
import dev.trunkline.mod.cell.web.WebUrl;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The plain parts of the phone's secure side: addresses, cookies, page links and what is saved. */
class SecurePhoneTest {
    @Test
    void addressesKeepTheirScheme() {
        var url = WebUrl.parse("HTTPS://Bank.craft/a?b=1");
        assertTrue(url.secure());
        assertEquals(443, url.port());
        assertEquals("https://bank.craft/a?b=1", url.toString());
        assertEquals("https://bank.craft/c", url.resolve("/c").toString());
        assertEquals("https://other.craft/", url.resolve("//other.craft/").toString());
        assertFalse(url.resolve("http://bank.craft/").secure());
        assertEquals("https://bank.craft:80/", WebUrl.parse("https://bank.craft:80").toString());
        assertFalse(WebUrl.parse("bank.craft").secure(), "a bare name stays plain http");
        assertNull(WebUrl.parse("ftp://bank.craft/"));
        assertNull(WebUrl.parse("trunkline:link?code=ABCD2345"));
    }

    @Test
    void secureCookiesNeverTravelInTheOpen() {
        var jar = new CookieJar();
        jar.store("bank.craft", "sid=1; Secure", 100, true);
        assertEquals("sid=1", jar.header("bank.craft", "/", 100, true));
        assertNull(jar.header("bank.craft", "/", 100, false));
        jar.store("bank.craft", "sid=2", 100, false);
        jar.store("bank.craft", "sid=; Max-Age=0", 100, false);
        assertEquals("sid=1", jar.header("bank.craft", "/", 100, true), "a plain page cannot touch it");
        jar.store("bank.craft", "x=1; Secure", 100, false);
        assertEquals("sid=1", jar.header("bank.craft", "/", 100, true), "nor set one");
    }

    @Test
    void phoneLinksOnlyExistOnSecurePages() {
        var link = "trunkline:confirm?id=0123456789abcdef0123456789abcdef";
        var html = "<a href=\"" + link + "\">Pay</a><a href=\"trunkline:link?code=abcd2345\">No</a>";
        var secure = HtmlParser.parse(html, WebUrl.parse("https://bank.craft/"));
        assertEquals(List.of(link), secure.blocks().stream().flatMap(b -> b.spans().stream())
                .map(s -> s.link()).filter(l -> l != null).toList());
        var plain = HtmlParser.parse(html, WebUrl.parse("http://bank.craft/"));
        assertTrue(plain.blocks().stream().flatMap(b -> b.spans().stream()).allMatch(s -> s.link() == null));
    }

    @Test
    void authoritiesAndSecureCookiesAreSaved() {
        var data = new PhoneData(UUID.randomUUID());
        data.trust("ca.craft");
        data.trust("ca.craft");
        data.cookies.store("bank.craft", "sid=1; Secure; Max-Age=100", 100, true);
        var back = PhoneData.load(data.save());
        assertEquals(List.of("ca.craft"), back.trusted());
        assertTrue(back.cookies.all().getFirst().secure());
        assertFalse(back.empty());
        back.distrust("ca.craft");
        assertTrue(back.trusted().isEmpty());
    }
}
