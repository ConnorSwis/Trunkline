package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.ObjectArguments;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.fax.ReceivedFax;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.mod.DeviceGrants;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.device.DevicePointer;
import dev.trunkline.mod.fax.FaxAction;
import dev.trunkline.mod.fax.FaxBlockEntity;
import dev.trunkline.mod.fax.FaxDocuments;
import dev.trunkline.mod.fax.FaxLibrary;
import dev.trunkline.mod.fax.FaxPageItem;
import dev.trunkline.mod.fax.FaxScreens;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;

/** The fax machine: what it prints and uses up, its slots, its screen's checks and one fax between two. */
public final class FaxGameTests {
    private static final BlockPos FAX = new BlockPos(1, 2, 2);
    private static final BlockPos FAR = new BlockPos(1, 2, 60);

    private static FaxBlockEntity fax(GameTestHelper helper, BlockPos pos) {
        return (FaxBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(pos));
    }

    private static int count(FaxBlockEntity fax, Item item) {
        int out = 0;
        for (int slot = 0; slot < fax.getContainerSize(); slot++) {
            if (fax.getItem(slot).is(item)) out += fax.getItem(slot).getCount();
        }
        return out;
    }

    private static void deliver(GameTestHelper helper, BlockPos pos, String... pages) {
        var library = Network.service(helper).faxes().library();
        var inbox = library.inbox(FaxLibrary.key(Network.pos(helper, pos)), 16);
        helper.assertTrue(inbox.store(new ReceivedFax(UUID.randomUUID().toString(), "201@acme.craft", "200@acme.craft",
                new FaxDocument("Order", List.of(pages)), 0, System.currentTimeMillis(), false)), "not stored");
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400)
    public void eachPageUsesPaperAndDyeOnceEvenWhenBroken(GameTestHelper helper) {
        var alice = Players.join(helper, "fax-alice", FAX);
        Devices.place(helper, FAX, ModContent.FAX_MACHINE, alice);
        var fax = fax(helper, FAX);
        fax.setItem(FaxBlockEntity.PAPER, new ItemStack(Items.PAPER, 2));
        fax.setItem(FaxBlockEntity.INK, new ItemStack(Items.BLUE_DYE, 5));
        deliver(helper, FAX, "one", "two", "three", "four");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(count(fax, ModContent.FAX_PAGE) == 2, "two pages"))
                .thenExecuteAfter(40, () -> {
                    helper.assertTrue("no_paper".equals(fax.printer()), fax.printer());
                    helper.assertTrue(count(fax, Items.BLUE_DYE) == 3, "dye");
                    // What was printed is remembered with the items, so loading again prints nothing twice.
                    var registries = helper.getLevel().registryAccess();
                    fax.loadWithComponents(fax.saveWithoutMetadata(registries), registries);
                    fax.setItem(FaxBlockEntity.PAPER, new ItemStack(Items.PAPER, 1));
                })
                .thenWaitUntil(() -> helper.assertTrue(count(fax, ModContent.FAX_PAGE) == 3, "third page"))
                .thenExecuteAfter(40, () -> {
                    helper.assertTrue(count(fax, Items.PAPER) == 0 && count(fax, Items.BLUE_DYE) == 2, "used");
                    fax.setItem(FaxBlockEntity.PAPER, new ItemStack(Items.PAPER, 3));
                    // Break it with the fourth page half printed.
                })
                .thenExecuteAfter(10, () -> {
                    // The machine keeps what is in it: only the machine itself falls.
                    var item = Moves.take(helper, FAX);
                    helper.assertTrue(item.get(DevicePointer.TYPE).contents(), "says it has things inside");
                    Moves.put(helper, FAX, item, alice);
                    var back = fax(helper, FAX);
                    helper.assertTrue(count(back, ModContent.FAX_PAGE) == 3 && count(back, Items.PAPER) == 3
                            && count(back, Items.BLUE_DYE) == 2, "as it was");
                })
                .thenWaitUntil(() -> helper.assertTrue(count(fax(helper, FAX), ModContent.FAX_PAGE) == 4, "fourth page"))
                .thenExecuteAfter(40, () -> helper.assertTrue(count(fax(helper, FAX), ModContent.FAX_PAGE) == 4
                        && count(fax(helper, FAX), Items.PAPER) == 2, "nothing printed twice"))
                .thenSucceed();
    }

    /** A full tray holds the fax back, says so, and printing goes on by itself once there is room. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400)
    public void aFullTrayWaitsAndSaysSo(GameTestHelper helper) {
        var alice = Players.join(helper, "fax-tray", FAX);
        Devices.place(helper, FAX, ModContent.FAX_MACHINE, alice);
        var fax = fax(helper, FAX);
        fax.setItem(FaxBlockEntity.PAPER, new ItemStack(Items.PAPER, 2));
        fax.setItem(FaxBlockEntity.INK, new ItemStack(Items.BLUE_DYE, 2));
        for (int slot = 3; slot < 9; slot++) fax.setItem(slot, new ItemStack(Items.STONE));
        deliver(helper, FAX, "one");
        helper.startSequence()
                .thenExecuteAfter(40, () -> {
                    helper.assertTrue("output_full".equals(fax.printer()), fax.printer());
                    helper.assertTrue(count(fax, Items.PAPER) == 2, "paper used with no room");
                    fax.removeItem(3, 1);
                })
                .thenWaitUntil(() -> helper.assertTrue(count(fax, ModContent.FAX_PAGE) == 1, "printed"))
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aMovedMachineKeepsItsFaxesNumberAndPaperAndACopyIsBlank(GameTestHelper helper) {
        var there = new BlockPos(4, 2, 2);
        var third = new BlockPos(6, 2, 2);
        var alice = Players.join(helper, "fax-move", FAX);
        Devices.place(helper, FAX, ModContent.FAX_MACHINE, alice);
        var fax = fax(helper, FAX);
        fax.setItem(FaxBlockEntity.PAPER, new ItemStack(Items.PAPER, 3));
        fax.grants().set(12, DeviceGrants.RECEIVE);
        deliver(helper, FAX, "one", "two");
        var service = Network.service(helper);
        var phones = service.engine().phones();
        var from = Network.pos(helper, FAX);
        phones.configure(phones.hostId(from), new PhoneConfig("250", "acme.craft", null, null, null));
        service.engine().setDevicePassword(from, "owner-only".getBytes(StandardCharsets.UTF_8));

        var item = Moves.take(helper, FAX);
        helper.assertTrue(service.faxes().library().find(FaxLibrary.key(from)) == null, "left behind");
        Moves.put(helper, there, item, alice);

        var moved = fax(helper, there);
        var to = Network.pos(helper, there);
        var book = service.faxes().library().find(FaxLibrary.key(to));
        helper.assertTrue(book != null && book.received().size() == 1
                && book.received().getFirst().document().pages().equals(List.of("one", "two")), "the fax");
        helper.assertTrue(count(moved, Items.PAPER) == 3, "paper");
        helper.assertTrue(moved.grants().has(12, DeviceGrants.RECEIVE), "rights");
        helper.assertTrue("250".equals(phones.config(phones.hostId(to)).number()), "number");
        helper.assertTrue(service.engine().hasDevicePassword(to), "password");

        // The same item once more is out of date: a blank machine, and nothing twice.
        Moves.put(helper, third, item, alice);
        var copy = Network.pos(helper, third);
        var other = service.faxes().library().find(FaxLibrary.key(copy));
        helper.assertTrue(count(fax(helper, third), Items.PAPER) == 0, "paper doubled");
        helper.assertTrue(other == null || other.received().isEmpty(), "fax doubled");
        helper.assertTrue(phones.config(phones.hostId(copy)) == null, "number doubled");
        helper.assertTrue(count(moved, Items.PAPER) == 3, "the first keeps its paper");
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void slotsTakeOnlyWhatBelongsThereAndBooksAreRead(GameTestHelper helper) {
        var alice = Players.join(helper, "fax-slots", FAX);
        Devices.place(helper, FAX, ModContent.FAX_MACHINE, alice);
        var fax = fax(helper, FAX);
        var book = new ItemStack(Items.WRITTEN_BOOK);
        book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough("Letter"),
                "someone", 0, List.of(Filterable.passThrough((Component) Component.literal("Dear you")),
                        Filterable.passThrough((Component) Component.literal("Bye"))), true));
        var document = FaxDocuments.read(book);
        helper.assertTrue(document.title().equals("Letter") && document.pages().equals(List.of("Dear you", "Bye")),
                "book: " + document);
        helper.assertTrue(fax.canPlaceItemThroughFace(FaxBlockEntity.DOCUMENT, book, Direction.UP), "book in");
        helper.assertTrue(fax.canPlaceItem(FaxBlockEntity.INK, new ItemStack(Items.RED_DYE)), "any dye");
        helper.assertTrue(!fax.canPlaceItem(FaxBlockEntity.PAPER, new ItemStack(Items.MAP)), "not paper");
        helper.assertTrue(!fax.canPlaceItem(FaxBlockEntity.OUTPUT, new ItemStack(Items.PAPER)), "output");
        helper.assertTrue(!fax.canTakeItemThroughFace(FaxBlockEntity.PAPER, new ItemStack(Items.PAPER),
                Direction.DOWN), "hoppers take only printed pages");
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theScreenChecksWhoIsActingAndFromWhere(GameTestHelper helper) {
        var alice = Players.join(helper, "fax-owner", FAX);
        var bob = Players.join(helper, "fax-other", FAX);
        Devices.place(helper, FAX, ModContent.FAX_MACHINE, alice);
        var send = new FaxAction.Send("201@acme.craft");
        equal(helper, "out_of_reach", FaxScreens.act(bob, send).key());
        helper.useBlock(FAX, bob);
        equal(helper, "no_document", FaxScreens.act(bob, send).key());
        equal(helper, "denied", FaxScreens.act(bob, new FaxAction.KnownOnly(true)).key());
        bob.standAt(helper, FAR);
        equal(helper, "out_of_reach", FaxScreens.act(bob, send).key());
        helper.succeed();
    }

    private static void equal(GameTestHelper helper, String code, String key) {
        helper.assertTrue(key.equals("gui.trunkline.fax.error." + code), "expected " + code + ", got " + key);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aProgramGivesItsNumberOnlyOnceItsOwnerUnlockedIt(GameTestHelper helper) {
        var alice = Players.join(helper, "fax-lua", FAX);
        Devices.place(helper, FAX, ModContent.FAX_MACHINE, alice);
        var peripheral = fax(helper, FAX).peripheral();
        helper.assertTrue("trunkline_fax".equals(peripheral.getType()), "type");
        var service = Network.service(helper);
        var node = Network.pos(helper, FAX);
        service.engine().setDevicePassword(node, "owner-only".getBytes(StandardCharsets.UTF_8));
        var computer = computer(12345);
        var number = new ObjectArguments(Map.of("registration", Map.of("number", "250", "domain", "acme.craft")));
        try {
            var refused = (Object[]) call(peripheral, "set", computer, number);
            helper.assertTrue(refused[0] == null && "denied".equals(refused[1]), "locked: " + refused[1]);
            call(peripheral, "unlock", computer, new ObjectArguments("owner-only"));
            var done = (Object[]) call(peripheral, "set", computer, number);
            helper.assertTrue(Boolean.TRUE.equals(done[0]), "set: " + java.util.Arrays.toString(done));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        var phones = service.engine().phones();
        helper.assertTrue("250".equals(phones.config(phones.hostId(node)).number()), "number");
        // The machine has its book at once, so it is listening again after a restart.
        helper.assertTrue(service.faxes().library().find(FaxLibrary.key(node)) != null, "no book");
        helper.succeed();
    }

    private static Object call(IPeripheral peripheral, String name, IComputerAccess computer, IArguments arguments)
            throws ReflectiveOperationException {
        for (var method : peripheral.getClass().getMethods()) {
            if (method.getName().equals(name)) {
                method.setAccessible(true); // the class itself is not public
                return method.invoke(peripheral, computer, arguments);
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static IComputerAccess computer(int id) {
        return (IComputerAccess) Proxy.newProxyInstance(FaxGameTests.class.getClassLoader(),
                new Class<?>[] { IComputerAccess.class }, (proxy, method, args) -> {
                    if (method.getName().equals("getID")) return id;
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    /** Needs the device grants of the commerce area. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void aComputerReadsAndSendsOnlyWithTheOwnersGrant(GameTestHelper helper) {
        var alice = Players.join(helper, "fax-grants", FAX);
        var bob = Players.join(helper, "fax-guest", FAX);
        Devices.place(helper, FAX, ModContent.FAX_MACHINE, alice);
        var fax = fax(helper, FAX);
        deliver(helper, FAX, "private");
        var peripheral = fax.peripheral();
        var computer = computer(4321);
        try {
            var refused = (Object[]) call(peripheral, "inbox", computer, new ObjectArguments());
            helper.assertTrue(refused[0] == null && "denied".equals(refused[1]), "no grant: " + refused[1]);
            helper.useBlock(FAX, bob);
            equal(helper, "denied", FaxScreens.act(bob, new FaxAction.SetGrant(4321, 2)).key());
            helper.useBlock(FAX, alice);
            var given = FaxScreens.act(alice, new FaxAction.SetGrant(4321, 2));
            helper.assertTrue(given.ok(), given.key());
            var list = (Object[]) call(peripheral, "inbox", computer, new ObjectArguments());
            helper.assertTrue(list[0] != null, "granted: " + java.util.Arrays.toString(list));
            var send = (Object[]) call(peripheral, "send", computer,
                    new ObjectArguments(Map.of("to", "201@acme.craft", "text", "hi")));
            helper.assertTrue(send[0] == null && "denied".equals(send[1]), "receive is not send: " + send[1]);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200)
    public void withAutomaticPrintingOffAFaxWaits(GameTestHelper helper) {
        var alice = Players.join(helper, "fax-manual", FAX);
        Devices.place(helper, FAX, ModContent.FAX_MACHINE, alice);
        var fax = fax(helper, FAX);
        fax.setItem(FaxBlockEntity.PAPER, new ItemStack(Items.PAPER));
        fax.setItem(FaxBlockEntity.INK, new ItemStack(Items.BLACK_DYE));
        helper.useBlock(FAX, alice);
        var off = FaxScreens.act(alice, new FaxAction.AutoPrint(false));
        helper.assertTrue(off.ok(), off.key());
        deliver(helper, FAX, "wait");
        helper.startSequence()
                .thenIdle(60)
                .thenExecute(() -> {
                    helper.assertTrue(fax.getItem(FaxBlockEntity.OUTPUT).isEmpty(), "printed by itself");
                    var book = Network.service(helper).faxes().library()
                            .find(FaxLibrary.key(Network.pos(helper, FAX)));
                    helper.useBlock(FAX, alice);
                    var asked = FaxScreens.act(alice, new FaxAction.PrintAgain(book.received().getFirst().seq()));
                    helper.assertTrue(asked.ok(), asked.key());
                })
                .thenWaitUntil(() -> helper.assertTrue(fax.getItem(FaxBlockEntity.OUTPUT).is(ModContent.FAX_PAGE),
                        "not printed"))
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600)
    public void aFaxGoesFromOneMachineAndPrintsAtTheOther(GameTestHelper helper) {
        var router = new BlockPos(3, 2, 2);
        var left = new BlockPos(2, 2, 2);
        var right = new BlockPos(4, 2, 2);
        var alice = Players.join(helper, "fax-pair", left);
        Devices.place(helper, router, ModContent.ROUTER, alice);
        Devices.place(helper, left, ModContent.FAX_MACHINE, alice);
        Devices.place(helper, right, ModContent.FAX_MACHINE, alice);
        var from = fax(helper, left);
        var to = fax(helper, right);
        var page = new ItemStack(Items.WRITTEN_BOOK);
        page.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough("Hello"),
                "someone", 0, List.of(Filterable.passThrough((Component) Component.literal("Across the wire"))), true));
        from.setItem(FaxBlockEntity.DOCUMENT, page);
        to.setItem(FaxBlockEntity.PAPER, new ItemStack(Items.PAPER));
        to.setItem(FaxBlockEntity.INK, new ItemStack(Items.BLACK_DYE));
        var engine = Network.engine(helper);
        helper.startSequence()
                .thenExecuteAfter(100, () -> {
                    helper.useBlock(left, alice);
                    var address = engine.builtinHost(Network.pos(helper, right)).interfaces().getFirst().address().address();
                    var outcome = FaxScreens.act(alice, new FaxAction.Send("ip:" + address + ":5060"));
                    helper.assertTrue(outcome.ok(), outcome.key());
                })
                .thenWaitUntil(() -> helper.assertTrue(to.getItem(FaxBlockEntity.OUTPUT).is(ModContent.FAX_PAGE),
                        "not printed yet: " + Network.service(helper).faxes().library()
                                .find(FaxLibrary.key(Network.pos(helper, left))).sent()))
                .thenExecute(() -> {
                    var content = to.getItem(FaxBlockEntity.OUTPUT).get(FaxPageItem.CONTENT);
                    helper.assertTrue(content.text().equals("Across the wire") && !content.verified(), "" + content);
                    helper.assertTrue(from.getItem(FaxBlockEntity.DOCUMENT).is(Items.WRITTEN_BOOK), "document stays");
                })
                .thenSucceed();
    }
}
