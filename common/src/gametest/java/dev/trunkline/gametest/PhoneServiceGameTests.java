package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.phone.CallInfo;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.fax.FaxAction;
import dev.trunkline.mod.fax.FaxBlockEntity;
import dev.trunkline.mod.fax.FaxLibrary;
import dev.trunkline.mod.fax.FaxScreens;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhoneScreens;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;

/**
 * Cellphones, the phone block and the fax machine against the shipped {@code pbxd} (with a certificate).
 */
public final class PhoneServiceGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 2);
    private static final BlockPos AP = new BlockPos(2, 2, 2);
    private static final BlockPos REGISTRY_CABLE = new BlockPos(3, 2, 1);
    private static final BlockPos REGISTRY = new BlockPos(3, 2, 0);
    private static final BlockPos CABLE = new BlockPos(4, 2, 2);
    private static final BlockPos NIC = new BlockPos(5, 2, 2);
    private static final BlockPos COMPUTER = new BlockPos(6, 2, 2);
    private static final BlockPos BLOCK_CABLE = new BlockPos(3, 2, 3);
    private static final BlockPos FAX = new BlockPos(3, 2, 4);
    private static final BlockPos DESK = new BlockPos(4, 2, 3);
    private static final String SSID = "services-gt";
    private static final String KEY = "sesame-street";
    private static final String DOMAIN = "print.craft";

    /** A computer which is the domain's phone exchange, as shipped. */
    private static final String SERVER = """
            local ok, problem = pcall(function()
              local registry = require('trunkline.registry')
              local address
              repeat
                local nic = trunkline.interfaces().eth0
                address = nic and nic.address
                if not address then sleep(0.2) end
              until address
              local done, _, message
              for _ = 1, 40 do
                done, _, message = registry.register('print.craft')
                if done then break end
                sleep(0.5)
              end
              assert(done, tostring(message))
              assert(registry.setRecords('print.craft', { { n = 'print.craft', t = 'A', a = address, ttl = 60 } }))
              -- The exchange is a package (examples/), not part of the jar.
              if not fs.exists('/pkg/exchange') then fs.copy('/rom/trunkline-test/exchange', '/pkg/exchange') end
              shell.setAlias('pbxd', '/pkg/exchange/pbxd.lua')
              assert(shell.run('pbxd', 'init', 'print.craft', '--signup', 'on', '--cert', 'on'))
              os.setComputerLabel('ready')
              shell.run('pbxd')
              error('the exchange stopped')
            end)
            if not ok then os.setComputerLabel('E ' .. tostring(problem)) end
            """;

    private static CellService cells() {
        return CellService.current();
    }

    private static CallInfo call(ServerPlayer player, UUID phone, PhoneState state) {
        return cells().calls(player, phone).stream().filter(c -> c.state() == state).findFirst().orElse(null);
    }

    private static String number(ServerPlayer player, UUID phone) {
        return cells().state(player, phone).number();
    }

    private static ItemStack book(String title, String text) {
        var book = new ItemStack(Items.WRITTEN_BOOK);
        book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough(title), "someone",
                0, List.of(Filterable.passThrough((Component) Component.literal(text))), true));
        return book;
    }

    private static String faxSent(GameTestHelper helper) {
        var book = Network.service(helper).faxes().library().find(FaxLibrary.key(Network.pos(helper, FAX)));
        return book == null || book.sent().isEmpty() ? "" : book.sent().getFirst().state();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 6 * LuaPacing.TIMEOUT_TICKS, batch = "phone_services")
    public void phonesUseARealExchangeAndPrintServer(GameTestHelper helper) {
        var alice = Players.join(helper, "svc-alice", new BlockPos(1, 2, 4));
        var bob = Players.join(helper, "svc-bob", new BlockPos(2, 2, 4));
        Devices.place(helper, ROUTER, ModContent.ROUTER, alice);
        Devices.place(helper, AP, ModContent.ACCESS_POINT, alice);
        helper.setBlock(REGISTRY_CABLE, ModContent.COPPER_CABLE);
        Devices.place(helper, REGISTRY, ModContent.REGISTRY_NODE, alice);
        helper.setBlock(CABLE, ModContent.COPPER_CABLE);
        helper.setBlock(NIC, ModContent.NETWORK_INTERFACE);
        helper.setBlock(BLOCK_CABLE, ModContent.COPPER_CABLE);
        Devices.place(helper, FAX, ModContent.FAX_MACHINE, alice);
        Devices.place(helper, DESK, ModContent.PHONE, alice);
        Network.service(helper).changeSettings(Network.pos(helper, AP),
                Map.of("ssid", SSID, "key", KEY, "range", "20"));
        TestComputers.boot(helper, COMPUTER, "computer_advanced", SERVER);

        var mine = new ItemStack(ModContent.CELLPHONE);
        var theirs = new ItemStack(ModContent.CELLPHONE);
        alice.getInventory().setItem(0, mine);
        bob.getInventory().setItem(0, theirs);
        var a = new UUID[1];
        var b = new UUID[1];
        var ask = new String[2];
        var fax = (FaxBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(FAX));
        var engine = Network.engine(helper);
        var deskPos = helper.absolutePos(DESK);

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, COMPUTER);
                    helper.assertTrue(label.equals("ready"), "server: " + label);
                    helper.assertTrue(CellphoneItem.id(mine) != null && CellphoneItem.id(theirs) != null, "no ids");
                }))
                .thenExecute(() -> {
                    a[0] = CellphoneItem.id(mine);
                    b[0] = CellphoneItem.id(theirs);
                    cells().join(alice, a[0], SSID, KEY);
                    cells().join(bob, b[0], SSID, KEY);
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(cells().state(alice, a[0]).online()
                        && cells().state(bob, b[0]).online(), "offline")))
                .thenIdle(100)
                .thenExecute(() -> {
                    cells().signUp(alice, a[0], DOMAIN, "Alice");
                    cells().signUp(bob, b[0], DOMAIN, "Bob");
                    helper.useBlock(FAX, alice);
                    var outcome = FaxScreens.act(alice, new FaxAction.SignUp(DOMAIN));
                    helper.assertTrue(outcome.ok(), outcome.key());
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var one = cells().state(alice, a[0]);
                    var two = cells().state(bob, b[0]);
                    var machine = engine.phones().config(engine.phones().hostId(Network.pos(helper, FAX)));
                    helper.assertTrue(one.registered() && two.registered() && machine != null
                            && engine.phones().status(engine.phones().hostId(Network.pos(helper, FAX))).registered(),
                            "sign-up: " + one + " / " + two + " / " + machine);
                }))
                // ---- a call through the exchange rings, with a proven caller ----
                .thenExecute(() -> cells().dial(alice, a[0], number(bob, b[0])))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var ringing = call(bob, b[0], PhoneState.RINGING_IN);
                    helper.assertTrue(ringing != null && ringing.verified(), "bob: " + cells().calls(bob, b[0])
                            + " alice: " + cells().state(alice, a[0]).call());
                }))
                .thenExecute(() -> cells().hangup(alice, a[0]))
                .thenWaitUntil(() -> helper.assertTrue(cells().calls(bob, b[0]).isEmpty()
                        && cells().calls(alice, a[0]).isEmpty(), "still calling"))
                // ---- a second call waits on the phone block, answered from its screen ----
                .thenExecute(() -> {
                    var address = engine.builtinHost(Network.pos(helper, DESK)).interfaces().getFirst().address();
                    helper.assertTrue(address != null, "the phone block has no address");
                    ask[0] = "ip:" + address.address();
                    cells().dial(alice, a[0], ask[0]);
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    helper.assertTrue(PhoneScreens.of(helper.getLevel().getServer()).openDesk(alice, deskPos) != null,
                            "no desk screen");
                    helper.assertTrue(engine.phones().status(engine.phones().hostId(Network.pos(helper, DESK)))
                            .state() == PhoneState.RINGING_IN, "not ringing");
                }))
                .thenExecute(() -> {
                    var desk = engine.phones().hostId(Network.pos(helper, DESK));
                    var screens = PhoneScreens.of(helper.getLevel().getServer());
                    var outcome = screens.deskAct(alice, deskPos, 1,
                            new PhoneAction.Answer(engine.phones().status(desk).callId()));
                    helper.assertTrue(outcome.ok(), outcome.key());
                    cells().dial(bob, b[0], ask[0]);
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(engine.phones()
                        .calls(engine.phones().hostId(Network.pos(helper, DESK))).stream()
                        .anyMatch(CallInfo::waiting), "nothing waiting")))
                .thenExecuteAfter(25, () -> {
                    var desk = engine.phones().hostId(Network.pos(helper, DESK));
                    var waiting = engine.phones().calls(desk).stream().filter(CallInfo::waiting).findFirst().orElseThrow();
                    var screens = PhoneScreens.of(helper.getLevel().getServer());
                    screens.openDesk(alice, deskPos);
                    var outcome = screens.deskAct(alice, deskPos, 2, new PhoneAction.Answer(waiting.callId()));
                    helper.assertTrue(outcome.ok(), outcome.key());
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var calls = engine.phones().calls(engine.phones().hostId(Network.pos(helper, DESK)));
                    helper.assertTrue(calls.size() == 2 && calls.stream().filter(CallInfo::held).count() == 1,
                            "desk: " + calls);
                }))
                .thenExecute(() -> {
                    engine.phones().hangupAll(engine.phones().hostId(Network.pos(helper, DESK)));
                    PhoneScreens.of(helper.getLevel().getServer()).deskAct(alice, deskPos, 3, new PhoneAction.Close());
                })
                .thenWaitUntil(() -> helper.assertTrue(cells().calls(bob, b[0]).isEmpty()
                        && cells().calls(alice, a[0]).isEmpty(), "still calling"))
                // ---- a fax to a phone number is refused like a number without a fax machine: here the phone block ----
                .thenExecute(() -> {
                    helper.useBlock(FAX, alice);
                    fax.setItem(FaxBlockEntity.DOCUMENT, book("To a phone", "from the machine"));
                    var outcome = FaxScreens.act(alice, new FaxAction.Send(ask[0]));
                    helper.assertTrue(outcome.ok(), outcome.key());
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(!faxSent(helper).equals("sending"),
                        "still sending")))
                .thenExecute(() -> {
                    ask[1] = faxSent(helper);
                    var outcome = FaxScreens.act(alice, new FaxAction.Send(number(bob, b[0])));
                    helper.assertTrue(outcome.ok(), outcome.key());
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(faxSent(helper).equals(ask[1])
                        && !ask[1].equals("receipt") && !ask[1].equals("delivered"),
                        "fax to a phone: " + faxSent(helper) + ", to a number without a machine: " + ask[1])))
                .thenExecute(() -> {
                    alice.getInventory().clearContent();
                    bob.getInventory().clearContent();
                    alice.leave();
                    bob.leave();
                    Network.clear(helper, AP, ROUTER, REGISTRY_CABLE, REGISTRY, CABLE, NIC, COMPUTER,
                            BLOCK_CABLE, FAX, DESK);
                })
                .thenSucceed();
    }
}
