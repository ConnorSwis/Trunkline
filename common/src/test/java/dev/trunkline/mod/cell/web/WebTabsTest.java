package dev.trunkline.mod.cell.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.host.HostStack;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The tabs of a phone: limits, closing, separate histories, bounded memory and the phone link. */
class WebTabsTest {
    private final NetEngine engine = new NetEngine(new NetLimits(), 7, (host, name, args) -> {
    });
    private final HostStack host = host();
    private final WebTabs tabs = new WebTabs(new CookieJar(), new Random(1), new OwnerKeys());

    private HostStack host() {
        var at = new NodePos("overworld", 0, 0, 0);
        engine.put(NodeSpec.device(at, NodeKind.NIC));
        engine.attachNic(1, "eth0", at);
        return engine.host(1);
    }

    private static WebPage page(String url, String link) {
        return new WebPage(url, 200, url, null,
                List.of(WebPage.Block.text(WebPage.Kind.TEXT, List.of(new WebPage.Span("x", link)))), List.of());
    }

    private void show(String url) {
        tabs.active().accept(page(url, null));
    }

    @Test
    void thereAreAtMostSixTabsAndClosingTheLastLeavesTheStartPage() {
        for (int i = 1; i < WebTabs.MAX_TABS; i++) assertTrue(tabs.open());
        assertFalse(tabs.open());
        assertEquals(6, tabs.list().size());
        for (var tab : tabs.list()) tabs.close(tab.id(), host, 1);
        assertEquals(1, tabs.list().size());
        assertTrue(tabs.active().atStart());
        assertEquals("", tabs.list().getFirst().address());
    }

    @Test
    void closingAnotherTabKeepsTheOneOnScreen() {
        int first = tabs.activeId();
        show("http://a.craft/");
        tabs.open();
        show("http://b.craft/");
        tabs.close(first, host, 1);
        assertEquals("http://b.craft/", tabs.active().address());
        assertEquals(1, tabs.list().size());
    }

    @Test
    void anAppsFullScreenEndsOffItsHostAndItsBackSurvivesALongHistory() {
        for (int i = 0; i < 40; i++) show("https://old.craft/" + i);
        var tab = tabs.active();
        tab.app("bank.craft");
        show("https://bank.craft/");
        assertEquals("bank.craft", tab.appShown());
        assertFalse(tab.appBack(), "back does not leave the app");
        show("https://bank.craft/two");
        assertTrue(tab.appBack());
        for (var other : new String[] { "https://evil.craft/", "http://bank.craft/", "https://bank.craft:8443/" }) {
            show(other);
            assertEquals("", tab.appShown(), other);
        }
        show("https://bank.craft/");
        assertEquals("bank.craft", tab.appShown());
        tab.app("");
        assertEquals("", tab.appShown());
    }

    @Test
    void everyTabHasItsOwnHistoryAndStartPage() {
        int first = tabs.activeId();
        show("http://a.craft/");
        show("http://a.craft/two");
        tabs.open();
        assertFalse(tabs.active().canBack());
        show("http://b.craft/");
        assertFalse(tabs.active().canBack());
        tabs.select(first, host, 1);
        assertTrue(tabs.active().canBack());
        assertEquals("http://a.craft/two", tabs.active().address());
        tabs.active().showStart();
        assertEquals("", tabs.active().address());
        assertNull(tabs.active().shown());
        tabs.active().back(host, 2);
        assertEquals("http://a.craft/two", tabs.active().address(), "back from the start page returns");
        assertFalse(tabs.active().loading(), "without loading again");
        assertEquals(List.of("http://b.craft/", "http://a.craft/two", "http://a.craft/"),
                tabs.recent().stream().map(WebTabs.Visit::url).toList());
        for (int i = 0; i < WebTabs.MAX_RECENT + 3; i++) show("http://c.craft/" + i);
        assertEquals(WebTabs.MAX_RECENT, tabs.recent().size());
        tabs.clearRecent();
        assertTrue(tabs.recent().isEmpty());
    }

    @Test
    void onlyThreePagesAreKeptAndADroppedOneLoadsAgainWhenShown() {
        int first = tabs.activeId();
        show("http://page1.craft/");
        for (int i = 2; i <= WebTabs.MAX_TABS; i++) {
            assertTrue(tabs.open());
            show("http://page" + i + ".craft/");
            assertTrue(tabs.loadedPages() <= WebTabs.MAX_LOADED);
        }
        assertEquals(WebTabs.MAX_LOADED, tabs.loadedPages());
        assertEquals("http://page1.craft/", tabs.list().getFirst().address(), "the list keeps the address");
        tabs.select(first, host, 1);
        assertTrue(tabs.active().loading());
        assertEquals("http://page1.craft/", tabs.active().address());
        assertTrue(tabs.loadedPages() < WebTabs.MAX_LOADED);
    }

    @Test
    void aSetUpLinkIsRefusedForAPageInABackgroundTab() {
        int bank = tabs.activeId();
        tabs.active().accept(page("https://bank.craft/", "trunkline:join?code=ABCD2345"));
        assertEquals("https://bank.craft/", tabs.joinTarget("ABCD2345"));
        tabs.open();
        assertNull(tabs.joinTarget("ABCD2345"));
        show("https://other.craft/");
        assertNull(tabs.joinTarget("ABCD2345"));
        tabs.select(bank, host, 1);
        assertNotNull(tabs.joinTarget("ABCD2345"));
        tabs.active().showStart();
        assertNull(tabs.joinTarget("ABCD2345"), "nor from behind the start page");
    }
}
