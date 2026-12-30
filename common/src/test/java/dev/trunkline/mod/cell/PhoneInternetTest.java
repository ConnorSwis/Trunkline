package dev.trunkline.mod.cell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.phone.PhoneConfig;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What the phone keeps for the internet update: the domain in effect, homepage, suggestions, reset. */
class PhoneInternetTest {
    private static PhoneConfig number(String domain) {
        return new PhoneConfig("100", domain, domain, null, "pw".getBytes(StandardCharsets.UTF_8));
    }

    private static PhoneData phone() {
        var data = new PhoneData(UUID.randomUUID());
        data.configure(number("tel.craft"));
        return data;
    }

    @Test
    void storedNumbersKeepTheirMeaningWhenASimBringsAnotherDomain() {
        var data = phone();
        data.saveContact(new PhoneData.Contact(0, "Bob", "101", ""));
        data.block("102", true);
        data.rebase("sim.craft");
        assertEquals("tel.craft", data.config().domain(), "the own number stays");
        assertEquals("sim.craft", data.domain());
        assertEquals("101@tel.craft", data.contacts().getFirst().number());
        assertEquals("Bob", data.nameOf("101@tel.craft"));
        assertNull(data.nameOf("101"), "a bare number now means one on the SIM's domain");
        assertEquals(List.of("102@tel.craft"), data.blocked());
        assertEquals("103", data.normalise("103@sim.craft"));

        var loaded = PhoneData.load(data.save());
        assertEquals("sim.craft", loaded.domain());
        assertEquals("tel.craft", loaded.config().domain());
        assertEquals("101@tel.craft", loaded.contacts().getFirst().number());

        loaded.rebase("tel.craft");
        assertEquals("Bob", loaded.nameOf("101"));
    }

    @Test
    void aPhoneWithoutASimIsSavedAsBefore() {
        var tree = phone().save();
        for (var key : List.of("domain", "home", "dismissed")) {
            assertFalse(tree.has(key), key);
        }
        var old = PhoneData.load(tree);
        assertEquals("tel.craft", old.domain());
        assertEquals("", old.home());
    }

    @Test
    void theHomepageIsAnAddressAndDismissalsAreBounded() {
        var data = phone();
        data.home("town.craft");
        assertEquals("http://town.craft/", data.home());
        assertEquals("invalid", assertThrows(NetException.class, () -> data.home("not an address")).code);
        assertEquals("http://town.craft/", data.home(), "kept");
        for (int i = 0; i <= PhoneData.MAX_DISMISSED; i++) data.dismiss("home", "h" + i + ".craft");
        assertFalse(data.dismissed("home", "h0.craft"), "the oldest is forgotten");
        assertTrue(data.dismissed("home", "h1.craft"));
        assertFalse(data.dismissed("search", "h1.craft"), "per kind");
        var loaded = PhoneData.load(data.save());
        assertEquals("http://town.craft/", loaded.home());
        assertTrue(loaded.dismissed("home", "h" + PhoneData.MAX_DISMISSED + ".craft"));
        loaded.home("");
        assertEquals("", loaded.home());
    }

    @Test
    void aResetPhoneHoldsNothingAndUsesNoIdTwice() {
        var data = phone();
        var bob = data.saveContact(new PhoneData.Contact(0, "Bob", "101", ""));
        data.saveBookmark(new PhoneData.Bookmark(0, "Town", "town.craft"));
        data.addIncoming("n1", "101", "hi", 5, true, "10.0.0.1");
        data.setPin(new byte[] {1}, new byte[] {2});
        data.home("town.craft");
        data.searchEngine("find.craft");
        data.dismiss("home", "h.craft");
        data.reset();
        assertNull(data.config());
        assertNull(data.domain());
        assertFalse(data.hasPin());
        assertTrue(data.empty(), "nothing is left");
        var loaded = PhoneData.load(data.save());
        assertTrue(loaded.empty());
        assertTrue(loaded.saveContact(new PhoneData.Contact(0, "Eve", "102", "")).id() > bob.id());
    }
}
