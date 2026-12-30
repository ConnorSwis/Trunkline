package dev.trunkline.mod.gui.phone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.web.HtmlParser;
import dev.trunkline.mod.cell.web.WebPage;
import dev.trunkline.mod.cell.web.WebUrl;
import dev.trunkline.mod.gui.phone.page.PageAction;
import dev.trunkline.mod.gui.phone.page.PhonePagePackets;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import dev.trunkline.mod.gui.phone.page.AppsView;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class PhoneScreensTest {
    /** While another page loads, the padlock still speaks of the site whose page is on screen. */
    @Test
    void thePadlockNamesThePageOnScreenNotTheOneLoading() {
        var shown = new WebPage("https://evil.craft/", 200, "Bank", null, List.of(), List.of());
        var row = PhoneScreens.web(new CellService.Web(shown, "https://bank.craft/", true, false, false, 1,
                List.of(), List.of(), ""), List.of(), List.of());
        assertTrue(row.secure());
        assertEquals("https://evil.craft/", row.securePage());
        assertEquals("https://bank.craft/", row.address());
    }

    /** A page too long for one packet says so instead of being cut without a word. */
    @Test
    void aLongWebPageIsCutWithALineSayingSo() {
        var line = WebPage.Block.text(WebPage.Kind.TEXT, List.of(new WebPage.Span("x".repeat(2000), null)));
        var shown = new WebPage("http://long.craft/", 200, "Long", null, Collections.nCopies(200, line), List.of());
        var row = PhoneScreens.web(new CellService.Web(shown, "http://long.craft/", false, false, false, 1,
                List.of(), List.of(), ""), List.of(), List.of());
        assertTrue(row.blocks().size() < 60);
        assertEquals(PhoneScreens.CUT, row.blocks().getLast().spans().getFirst().text());
    }

    @Test
    void onlyTheSectionsOnScreenAreAskedFor() {
        assertEquals(List.of("apps"), PhoneScreens.sections("home"));
        assertEquals(List.of("sim"), PhoneScreens.sections("sim"));
        assertEquals(List.of(), PhoneScreens.sections("messages"));
    }

    @Test
    void aPageCarriesNoMoreThanThePacketHolds() {
        var app = new AppsView.App("shop", "Shop", "shop.craft", "", false, false, 0, false);
        var capped = (AppsView) PhoneScreens.capped(new AppsView(Collections.nCopies(100, app), List.of(),
                AppsView.Offer.NONE, 0, ""));
        assertEquals(PhonePagePackets.MAX_LIST, capped.apps().size());
    }

    @Test
    void pageActionsWithOverlongTextAreRefused() {
        var error = assertThrows(NetException.class, () -> PhoneScreens.bounded(
                new PageAction.Apps(new AppsAction.Look("x".repeat(600)))));
        assertEquals("invalid", error.code);
    }

    /** 40 rows of a store's list are more than 256 runs: none of them may be cut off. */
    @Test
    void aTableWithLinksKeepsEveryRow() {
        var cell = "<td>Name</td><td>About</td><td><a href=\"/get\">Get</a></td>";
        var parsed = HtmlParser.parse("<table>" + ("<tr>" + cell + cell + "</tr>").repeat(40) + "</table>",
                WebUrl.parse("https://store.craft/"));
        var shown = new WebPage("https://store.craft/", 200, "Store", null, parsed.blocks(), List.of());
        var row = PhoneScreens.web(new CellService.Web(shown, "https://store.craft/", false, false, false, 1,
                List.of(), List.of(), ""), List.of(), List.of());
        var spans = row.blocks().getFirst().spans();
        assertEquals(40, spans.stream().filter(x -> x.text().equals("\n")).count());
        assertEquals(80, spans.stream().filter(x -> !x.link().isEmpty()).count());
    }
}
