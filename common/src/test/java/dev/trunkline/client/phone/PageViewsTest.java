package dev.trunkline.client.phone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.trunkline.mod.gui.phone.page.AppsView;
import dev.trunkline.mod.gui.phone.page.SimView;
import dev.trunkline.mod.gui.phone.page.SuggestView;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Sections which arrive on their own are merged by phone. */
class PageViewsTest {
    @AfterEach
    void empty() {
        PageViews.forget();
    }

    @Test
    void oneSectionLeavesTheOthersAndOtherPhonesAlone() {
        var suggest = SuggestView.EMPTY;
        var sim = SimView.of(true, false, "active", "5550100", "a.craft", "x.a.craft", "", "");
        PageViews.put("one", suggest);
        PageViews.put("one", sim);
        assertSame(suggest, PageViews.of("one").suggest);
        assertSame(sim, PageViews.of("one").sim);
        assertNull(PageViews.of("one").apps);
        assertNull(PageViews.of("two").suggest);
    }

    @Test
    void theLaterOfTheSameSectionReplacesTheEarlier() {
        PageViews.put("one", new AppsView(List.of(), List.of(), AppsView.Offer.NONE, 3, ""));
        PageViews.put("one", AppsView.EMPTY);
        assertEquals(0, PageViews.of("one").apps.unread());
    }

    @Test
    void leavingForgetsEveryPhone() {
        PageViews.put("one", SuggestView.EMPTY);
        PageViews.forget();
        assertNull(PageViews.of("one").suggest);
    }

    @Test
    void ninePhonesKeepEight() {
        for (int i = 0; i < 9; i++) PageViews.put("phone" + i, SuggestView.EMPTY);
        assertNull(PageViews.of("phone0").suggest);
        assertSame(SuggestView.EMPTY, PageViews.of("phone8").suggest);
    }
}
