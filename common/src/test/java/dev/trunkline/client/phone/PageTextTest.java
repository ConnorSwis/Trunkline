package dev.trunkline.client.phone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PageTextTest {
    @Test
    void aCodeIsTakenWithoutBlanksAndDashes() {
        assertEquals("ABCD2345", PageText.code(" abcd-23 45\n"));
        assertEquals("", PageText.code(" - "));
    }

    @Test
    void aHomepageIsANameOrAnAddress() {
        assertTrue(PageText.homepage("town.craft"));
        assertTrue(PageText.homepage(" https://town.craft/a "));
        assertTrue(PageText.homepage("http://intranet"));
        assertFalse(PageText.homepage("town"));
        assertFalse(PageText.homepage(""));
        assertFalse(PageText.homepage("my town.craft"));
        assertFalse(PageText.homepage("a.craft/" + "x".repeat(260)));
    }

    @Test
    void theClickWhichEntersTheAddressLineSelectsIt() {
        assertTrue(PageText.selectsAll("url-box", true, 0));
        assertFalse(PageText.selectsAll("url-box", false, 0), "a second click puts the cursor");
        assertFalse(PageText.selectsAll("url-box", true, 1));
        assertFalse(PageText.selectsAll("websearch-box", true, 0));
        assertFalse(PageText.selectsAll(null, true, 0));
    }

    @Test
    void aHeldJobCanStillChange() {
        assertTrue(PageText.active("held"));
        assertTrue(PageText.active("printing"));
        assertFalse(PageText.active("done"));
        assertFalse(PageText.active("failed"));
        assertFalse(PageText.active(""));
    }
}
