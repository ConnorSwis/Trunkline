package dev.trunkline.mod.cell;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.core.phone.PhoneStatus;
import dev.trunkline.mod.cell.web.CookieJar;
import dev.trunkline.mod.cell.web.HtmlParser;
import dev.trunkline.mod.cell.web.Pictures;
import dev.trunkline.mod.cell.web.WebPage;
import dev.trunkline.mod.cell.web.WebUrl;
import dev.trunkline.mod.net.AtomicFiles;
import dev.trunkline.mod.net.TreeNbt;
import dev.trunkline.mod.persist.WorldStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CellFixTest {
    private static PhoneData phone(String domain) {
        var data = new PhoneData(UUID.randomUUID());
        if (domain != null) data.configure(config(domain));
        return data;
    }

    private static PhoneConfig config(String domain) {
        return new PhoneConfig("100", domain, domain, null, "pw".getBytes(StandardCharsets.UTF_8));
    }

    // ---- cookies ----

    @Test
    void aCookieLineWithoutAnythingIsIgnored() {
        var jar = new CookieJar();
        for (var line : List.of(";", ";;;", "")) assertDoesNotThrow(() -> jar.store("a.craft", line, 0), line);
        assertTrue(jar.all().isEmpty());
    }

    @Test
    void deletingAnUnknownCookieEvictsNothing() {
        var jar = new CookieJar();
        jar.store("bank.craft", "session=1", 0);
        for (int i = 1; i < CookieJar.MAX_COOKIES; i++) jar.store("bank.craft", "c" + i + "=1", 0);
        jar.store("evil.craft", "x=; Max-Age=0", 0);
        assertEquals(CookieJar.MAX_COOKIES, jar.all().size());
        assertEquals("session", jar.all().getFirst().name());
        jar.store("bank.craft", "session=; Max-Age=0", 0);
        assertEquals(CookieJar.MAX_COOKIES - 1, jar.all().size(), "a real deletion still works");
    }

    // ---- pages and pictures ----

    @Test
    void manyAmpersandsAreParsedQuickly() {
        var base = WebUrl.parse("a.craft");
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> HtmlParser.parse("&".repeat(2_000_000), base));
    }

    @Test
    void anOuterTableKeepsItsRowsAroundANestedOne() {
        var parsed = HtmlParser.parse("<table><tr><td>Price list</td></tr><tr><td><table><tr><td>a</td></tr></table>"
                + "</td></tr><tr><td>end</td></tr></table>", WebUrl.parse("a.craft"));
        var rows = new ArrayList<List<String>>();
        for (var block : parsed.blocks()) {
            if (block.kind() == WebPage.Kind.TABLE) rows.addAll(block.rows());
        }
        assertEquals(List.of(List.of("Price list"), List.of("a"), List.of("end")), rows);
    }

    @Test
    void drawingCharactersOfAPictureAreKept() {
        var picture = Pictures.parse("bimg", "{{{\"\\128\\143\\159a\\160\\5\",\"000000\",\"ffffff\"}}}");
        assertNotNull(picture);
        assertEquals("\u0080\u008f\u009fa  ", picture.text().getFirst());
    }

    // ---- banners ----

    @Test
    void theBannerShowsAContactByNameAloneAndNoAddress() {
        var data = phone("home.craft");
        data.saveContact(new PhoneData.Contact(0, "Alice", "1001@home.craft", ""));
        assertEquals("Alice", CellRules.banner(data, "1001@home.craft"));
        assertEquals("1003", CellRules.banner(data, "1003@home.craft"), "a stranger is its number");
        assertEquals("ip:10.0.0.9", CellRules.banner(data, "ip:10.0.0.9"), "dialled by address: that is the number");
        var long_ = CellRules.banner(data, "A very long claimed name indeed (verified)");
        assertEquals("Unknown number", long_, "what is no identity is not repeated");
        data.saveContact(new PhoneData.Contact(0, "A contact with a rather long one", "1002@home.craft", ""));
        assertEquals("A contact with a rather long one", CellRules.banner(data, "1002@home.craft"), "the longest name, whole");
    }

    @Test
    void aStrangerCallingItselfLikeAContactIsNotShownAsThatContact() {
        var data = phone("home.craft");
        data.saveContact(new PhoneData.Contact(0, "Alice", "1001@home.craft", ""));
        for (var claim : List.of("Alice", "Alice@home.craft", "Alice@evil.craft")) {
            assertNotEquals("Alice", CellRules.banner(data, claim), claim);
        }
    }

    // ---- messages ----

    @Test
    void aFloodFromOneComputerLeavesOtherMessagesAlone() {
        var data = phone("home.craft");
        data.addIncoming("friend", "101", "hi", 1, true, "10.0.0.2");
        data.addOutgoing("mine", "101", "hello", 2);
        data.addIncoming("direct", "ip:10.0.0.3", "psst", 3, false, "10.0.0.3");
        for (int i = 0; i < 1000; i++) data.addIncoming("spam" + i, "from" + i, "x", 4, false, "10.0.0.66");
        assertEquals(PhoneData.MAX_MESSAGES, data.messages().size());
        assertEquals(2, data.conversation("101").size());
        assertEquals(1, data.conversation("ip:10.0.0.3").size());
        assertEquals("spam999", data.messages().getLast().id(), "the newest still arrives");
    }

    @Test
    void aFloodThroughTheExchangeLeavesOtherMessagesAlone() {
        var data = phone("home.craft");
        data.addIncoming("friend", "101", "hi", 1, true, "10.0.0.2");
        for (int i = 0; i < 1000; i++) data.addIncoming("spam" + i, "666", "x", 4, true, "10.0.0.2");
        assertEquals(1, data.conversation("101").size());
        assertEquals(PhoneData.MAX_MESSAGES, data.messages().size());
    }

    @Test
    void threadsSurviveGettingChangingAndLosingANumber() {
        var data = phone(null);
        data.addIncoming("n1", "200@b.craft", "hi", 1, false, "10.0.0.2");
        data.configure(config("b.craft"));
        assertEquals(1, data.conversation("200@b.craft").size());
        assertEquals(1, data.conversation("200").size());
        assertTrue(data.markRead("200@b.craft"));
        assertEquals(0, data.unread());

        data.addRecent("200", true, true, 1, 1);
        data.configure(config("c.craft"));
        assertEquals("200@b.craft", data.messages().getFirst().peer());
        assertEquals("200@b.craft", data.recents().getFirst().peer());
        assertTrue(data.conversation("200").isEmpty(), "200 is somebody else here");
        assertEquals(1, data.conversation("200@b.craft").size());

        data.configure(config("b.craft"));
        data.configure(null);
        assertEquals("200@b.craft", data.messages().getFirst().peer());
    }

    @Test
    void contactsKeepTheirMeaningWhenTheDomainChanges() {
        var data = phone("a.craft");
        data.saveContact(new PhoneData.Contact(0, "Bob", "200", ""));
        data.configure(config("c.craft"));
        assertEquals("Bob", data.nameOf("200@a.craft"));
        assertNull(data.nameOf("200"));
    }

    @Test
    void storedPeersWithTheOwnDomainAreRepairedOnLoading() {
        var data = phone(null);
        data.addIncoming("n1", "200@b.craft", "hi", 1, false, "10.0.0.2");
        data.config = config("b.craft");
        assertEquals("200", PhoneData.load(data.save()).messages().getFirst().peer());
    }

    // ---- calls and carrying ----

    private static PhoneStatus status(PhoneState state, String direction, boolean consented) {
        return new PhoneStatus(state, "new", "101", null, direction, true, false, consented, false, null);
    }

    @Test
    void diallingEachOtherIsOneCall() {
        assertTrue(CellRules.sameCall(true, false, status(PhoneState.ACTIVE, "in", true)));
        assertFalse(CellRules.sameCall(true, false, status(PhoneState.RINGING_IN, "in", false)));
        assertFalse(CellRules.sameCall(true, true, status(PhoneState.ACTIVE, "in", true)));
        assertFalse(CellRules.sameCall(false, false, status(PhoneState.ACTIVE, "in", true)));
        assertFalse(CellRules.sameCall(true, false, status(PhoneState.DIALING, "out", true)));
    }

    @Test
    void aFifthPhoneDoesNotCutTheCallOnAnother() {
        var seats = new ArrayList<CellRules.Seat<String>>();
        var added = UUID.randomUUID();
        seats.add(new CellRules.Seat<>(added, "p", false, false));
        for (int i = 0; i < 3; i++) seats.add(new CellRules.Seat<>(UUID.randomUUID(), "p", false, true));
        var calling = UUID.randomUUID();
        seats.add(new CellRules.Seat<>(calling, "p", true, true));
        var chosen = CellRules.choose(seats, 4);
        assertEquals(4, chosen.size());
        assertTrue(chosen.contains(calling));
        assertFalse(chosen.contains(added), "running phones stay on");
    }

    @Test
    void aCreativePlayersPhoneStaysOnWhileItIsMoved() {
        assertTrue(CellRules.lingers(true, 100, 101));
        assertFalse(CellRules.lingers(true, 100, 100 + CellRules.LINGER_TICKS));
        assertFalse(CellRules.lingers(false, 100, 101));
    }

    // ---- the data files ----

    private static CompoundTag oldFile(UUID id) {
        var directory = new PhoneDirectory();
        directory.getOrCreate(id).configure(config("a.craft"));
        var tag = new CompoundTag();
        tag.put("data", TreeNbt.write(directory.save()));
        return NbtUtils.addCurrentDataVersion(tag);
    }

    @Test
    void shardsOfAnEarlierVersionAreRefusedAndKeptAsTheyAre(@TempDir Path dir) throws Exception {
        SharedConstants.tryDetectVersion();
        var root = dir.resolve("trunkline");
        var shard = root.resolve(CellSavedData.file(1) + ".dat");
        var store = WorldStore.open(root);
        try {
            // As saved before 0.4.0-dev.1: a version and no marker.
            var old = TreeNbt.write(new Tree().put("version", 3).put("phones", java.util.List.of()));
            assertTrue(store.register(CellSavedData.file(1), () -> old).writeNow());
        } finally {
            store.close();
        }
        var before = Files.readAllBytes(shard);
        var again = WorldStore.open(root);
        try {
            var data = CellSavedData.open(again);
            assertNull(data.directory(), "cellphones stay off");
            data.saveShards();
            again.flush();
            assertArrayEquals(before, Files.readAllBytes(shard));
            assertFalse(Files.exists(root.resolve(CellSavedData.file(1) + ".dat.bak")));
        } finally {
            again.close();
        }
    }

    @Test
    void onlyChangedShardsAreWrittenAndADamagedOneTakesOnlyItsPhones(@TempDir Path dir) throws Exception {
        SharedConstants.tryDetectVersion();
        var one = new UUID(0, 1);
        var two = new UUID(0, 2);
        var root = dir.resolve("trunkline");
        var store = WorldStore.open(root);
        try {
            var data = CellSavedData.open(store);
            data.directory().getOrCreate(one);
            data.directory().getOrCreate(two);
            data.saveShards();
            store.flush();
            assertEquals(java.util.List.of("01", "02"), store.list("phones"));
            var stamp = Files.getLastModifiedTime(root.resolve("phones/02.dat"));
            data.directory().get(one).configure(config("a.craft"));
            data.saveShards();
            store.flush();
            assertTrue(Files.exists(root.resolve("phones/01.dat.bak")), "shard 01 was rewritten");
            assertFalse(Files.exists(root.resolve("phones/02.dat.bak")), "shard 02 was not");
            assertEquals(stamp, Files.getLastModifiedTime(root.resolve("phones/02.dat")));
        } finally {
            store.close();
        }
        var junk = "junk".getBytes(StandardCharsets.UTF_8);
        Files.write(root.resolve("phones/02.dat"), junk);
        var again = WorldStore.open(root);
        try {
            var data = CellSavedData.open(again);
            assertNotNull(data.directory().get(one));
            assertNull(data.directory().get(two));
            assertThrows(NetException.class, () -> data.directory().getOrCreate(two));
            data.saveShards();
            again.flush();
            assertArrayEquals(junk, Files.readAllBytes(root.resolve("phones/02.dat")), "never overwritten");
        } finally {
            again.close();
        }
    }

    @Test
    void aShardSnapshotSharesNothingWhichCanStillChange() {
        var id = UUID.randomUUID();
        var directory = new PhoneDirectory();
        var phone = directory.getOrCreate(id);
        phone.configure(config("a.craft"));
        var salt = new byte[] {1, 2, 3};
        phone.setPin(salt, new byte[] {4, 5, 6});
        var tree = directory.snapshot(PhoneDirectory.shard(id));
        var before = TreeNbt.write(tree);
        // The writer thread reads the snapshot later: nothing done to the phone or its arrays may show in it.
        var live = directory.save(PhoneDirectory.shard(id)).getTrees("phones").getFirst().getTree("pin");
        java.util.Arrays.fill(live.getBytes("salt"), (byte) 9);
        java.util.Arrays.fill(live.getBytes("hash"), (byte) 9);
        phone.saveContact(new PhoneData.Contact(0, "Ann", "100", ""));
        assertEquals(before, TreeNbt.write(tree));
    }
}
