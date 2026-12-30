package dev.trunkline.mod.cell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.persist.PersistException;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.phone.CallFilter;
import dev.trunkline.core.phone.PhoneConfig;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PhoneDataTest {
    private static PhoneData phone() {
        var data = new PhoneData(UUID.randomUUID());
        data.config = new PhoneConfig("100", "tel.craft", "tel.craft", null, "pw".getBytes(StandardCharsets.UTF_8));
        return data;
    }

    private static void refused(String code, Runnable action) {
        assertEquals(code, assertThrows(NetException.class, action::run).code);
    }

    @Test
    void contactsCanBeMadeChangedAndDeletedWithinTheirLimits() {
        var data = phone();
        var bob = data.saveContact(new PhoneData.Contact(0, " Bob ", "101", ""));
        assertEquals("Bob", bob.name());
        assertEquals("Bob", data.nameOf("101@tel.craft"), "the own domain is left out");
        data.saveContact(new PhoneData.Contact(bob.id(), "Robert", "101@far.craft", "work"));
        assertEquals("Robert", data.nameOf("101@far.craft"));
        assertNull(data.nameOf("101"));
        refused("invalid", () -> data.saveContact(new PhoneData.Contact(0, "", "101", "")));
        refused("invalid", () -> data.saveContact(new PhoneData.Contact(0, "x".repeat(33), "101", "")));
        refused("invalid", () -> data.saveContact(new PhoneData.Contact(0, "a\nb", "101", "")));
        refused("invalid", () -> data.saveContact(new PhoneData.Contact(0, "a", "not a number", "")));
        refused("not_found", () -> data.saveContact(new PhoneData.Contact(999, "a", "101", "")));
        data.deleteContact(bob.id());
        refused("not_found", () -> data.deleteContact(bob.id()));
        for (int i = 0; i < PhoneData.MAX_CONTACTS; i++) {
            data.saveContact(new PhoneData.Contact(0, "c" + i, "200", ""));
        }
        refused("limit", () -> data.saveContact(new PhoneData.Contact(0, "one more", "200", "")));
    }

    @Test
    void messagesAreBoundedDeduplicatedAndKeepTheirState() {
        var data = phone();
        assertTrue(data.addIncoming("n1", "101@tel.craft", "hi", 5, true, "10.0.0.1"));
        assertFalse(data.addIncoming("n1", "101", "hi", 6, true, "10.0.0.1"), "a retransmission");
        assertEquals(1, data.unread());
        assertTrue(data.markRead("101"));
        assertFalse(data.markRead("101"));
        var sent = data.addOutgoing("n2", "101", "hello", 7);
        assertEquals(PhoneData.Delivery.SENDING, sent.state());
        data.failPending("offline");
        assertEquals(PhoneData.Delivery.FAILED, data.message(sent.key()).state());
        assertEquals(2, data.conversation("101@tel.craft").size());
        data.deleteConversation("101");
        assertTrue(data.messages().isEmpty());
        for (int i = 0; i < PhoneData.MAX_MESSAGES + 30; i++) data.addIncoming("m" + i, "101", "x", i, true, "");
        assertEquals(PhoneData.MAX_MESSAGES, data.messages().size());
        assertEquals("m30", data.messages().getFirst().id(), "the oldest go first");
        for (var bad : new String[] { "", "x".repeat(501), "\u0007", "\ud800" }) {
            refused("invalid", () -> PhoneData.checkText(bad));
        }
        PhoneData.checkText("line\nline \ud83d\ude00");
    }

    @Test
    void bookmarksAreOrderedAndRecentsBounded() {
        var data = phone();
        var first = data.saveBookmark(new PhoneData.Bookmark(0, "", "a.craft"));
        var second = data.saveBookmark(new PhoneData.Bookmark(0, "B", "b.craft"));
        data.moveBookmark(second.id(), -1);
        data.moveBookmark(second.id(), -1);
        assertEquals("B", data.bookmarks().getFirst().title());
        assertEquals("a.craft", data.bookmarks().getLast().title());
        data.deleteBookmark(first.id());
        refused("not_found", () -> data.moveBookmark(first.id(), 1));
        for (int i = 0; i < 80; i++) data.addRecent("101", true, false, i, 0);
        assertEquals(PhoneData.MAX_RECENTS, data.recents().size());
        assertEquals(79, data.recents().getFirst().at());
    }

    @Test
    void everythingSurvivesSavingAndNewerOrDamagedDataIsRefused() {
        var directory = new PhoneDirectory();
        var id = UUID.randomUUID();
        var data = directory.getOrCreate(id);
        data.deviceId = 42;
        data.config = new PhoneConfig("100", "tel.craft", "tel.craft", null, "pw".getBytes(StandardCharsets.UTF_8));
        data.settings(new PhoneData.Settings(3, true, 5));
        data.saveContact(new PhoneData.Contact(0, "Bob", "101", "note"));
        data.addRecent("101", false, true, 3, 9);
        data.addIncoming("n1", "101", "hi \u00e9", 5, false, "10.0.0.1");
        data.addOutgoing("n2", "101", "on the way", 6);
        data.saveBookmark(new PhoneData.Bookmark(0, "Site", "site.craft"));
        data.cookies.store("site.craft", "session=abc; Path=/", 0);

        var back = PhoneDirectory.load(directory.save()).get(id);
        assertEquals(42, back.deviceId);
        assertEquals("100", back.config().number());
        assertEquals(data.settings(), back.settings());
        assertEquals(data.contacts(), back.contacts());
        assertEquals(data.recents(), back.recents());
        assertEquals(data.bookmarks(), back.bookmarks());
        assertEquals("session=abc", back.cookies.header("site.craft", "/", 0));
        assertEquals("hi \u00e9", back.messages().getFirst().text());
        assertEquals(PhoneData.Delivery.FAILED, back.messages().getLast().state(), "it was on its way");

        assertThrows(PersistException.class, () -> PhoneDirectory.load(directory.save().put("version", 99)));
        assertThrows(PersistException.class, () -> PhoneDirectory.load(PhoneDirectory.MIGRATIONS.header()
                .put("phones", java.util.List.of(new Tree().put("id", "nonsense")))));
    }

    @Test
    void dataOfAnEarlierVersionIsRefusedWithOneSentence() {
        assertEquals(1, new PhoneDirectory().save().getLong("version"));
        for (long version : new long[] { 1, 3 }) {
            var old = new Tree().put("version", version).put("phones", java.util.List.of());
            var error = assertThrows(PersistException.class, () -> PhoneDirectory.load(old));
            assertEquals(dev.trunkline.core.persist.Migrations.EARLIER, error.getMessage());
        }
    }

    @Test
    void blockListAndDoNotDisturbDecideWhoRings() {
        var data = phone();
        var silenced = new java.util.ArrayList<String>();
        data.block("101@tel.craft", true);
        data.doNotDisturb(true);
        var filter = data.screen((from, verified) -> silenced.add(from));
        assertFalse(filter.accepts(CallFilter.Kind.CALL, "101", true), "blocked");
        assertFalse(filter.accepts(CallFilter.Kind.TEXT, "101@tel.craft", false), "a block covers texts");
        assertFalse(filter.accepts(CallFilter.Kind.FAX, "101", false), "and fax");
        assertFalse(filter.accepts(CallFilter.Kind.CALL, "102@tel.craft", false), "do not disturb, a claimed number");
        assertFalse(filter.accepts(CallFilter.Kind.CALL, "103", false), "do not disturb");
        assertTrue(filter.accepts(CallFilter.Kind.TEXT, "103", false), "texts still arrive");
        assertEquals(java.util.List.of("102@tel.craft", "103"), silenced, "blocked calls leave no trace");
        data.block("101", false);
        data.doNotDisturb(false);
        assertTrue(data.screen((from, verified) -> { }).accepts(CallFilter.Kind.CALL, "101", false));
    }

    @Test
    void callSettingsAreBoundedCheckedAndSaved() {
        var data = phone();
        for (int i = 0; i < PhoneData.MAX_BLOCKED; i++) data.block("3" + i, true);
        refused("limit", () -> data.block("999", true));
        refused("invalid", () -> data.block("not a number", true));
        refused("invalid", () -> data.forward("", PhoneData.FORWARD_ALWAYS));
        refused("invalid", () -> data.forward("ip:10.0.0.1", PhoneData.FORWARD_ALWAYS));
        refused("invalid", () -> data.forward("101", 7));
        data.forward("101@far.craft", PhoneData.FORWARD_FALLBACK);
        data.doNotDisturb(true);
        for (int i = 0; i < 200; i++) data.missedCall();
        var again = PhoneData.load(data.save());
        assertEquals(data.blocked(), again.blocked());
        assertTrue(again.doNotDisturb());
        assertEquals("101@far.craft", again.forwardTo());
        assertEquals(PhoneData.FORWARD_FALLBACK, again.forwardMode());
        assertEquals(99, again.missed());
        again.seenMissed();
        assertEquals(0, again.missed());
    }
}
