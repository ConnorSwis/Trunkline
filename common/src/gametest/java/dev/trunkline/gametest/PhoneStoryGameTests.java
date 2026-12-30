package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.cell.PhoneData;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

/** What happens to a phone in play: a slow site, a chest while it is in a call, and its holder's death. */
public final class PhoneStoryGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 2);
    private static final BlockPos AP = new BlockPos(2, 2, 2);
    private static final BlockPos CABLE = new BlockPos(4, 2, 2);
    private static final BlockPos NIC = new BlockPos(5, 2, 2);
    private static final BlockPos COMPUTER = new BlockPos(6, 2, 2);
    private static final BlockPos CHEST = new BlockPos(1, 2, 5);
    private static final String SSID = "story-gt";
    private static final String KEY = "sesame-street";

    /** Takes every connection and never answers. */
    private static final String SLOW = """
            local ok, problem = pcall(function()
              local net = require('trunkline.net')
              local address
              repeat
                sleep(0.5)
                local eth = trunkline.interfaces().eth0
                address = eth and eth.address
              until address
              local scheduler = net.scheduler()
              assert(net.serve(80, function() sleep(120) end, { scheduler = scheduler, maxClients = 4 }))
              os.setComputerLabel('ready ' .. address:match('^[^/]+'))
              scheduler:run()
            end)
            if not ok then os.setComputerLabel('E ' .. tostring(problem)) end
            """;

    private static CellService cells() {
        return CellService.current();
    }

    private static boolean held(ServerPlayer player, UUID phone) {
        try {
            cells().state(player, phone);
            return true;
        } catch (NetException e) {
            return false;
        }
    }

    private static String call(ServerPlayer player, UUID phone) {
        var call = cells().state(player, phone).call();
        return call == null ? "none" : call.state();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 6 * LuaPacing.TIMEOUT_TICKS, batch = "phone_story")
    public void aPhoneInAChestOrAtADeathIsOffAndKeepsWhatItHolds(GameTestHelper helper) {
        var alice = Players.join(helper, "story-alice", new BlockPos(1, 2, 3));
        var bob = Players.join(helper, "story-bob", new BlockPos(3, 2, 4));
        Devices.place(helper, ROUTER, ModContent.ROUTER, alice);
        Devices.place(helper, AP, ModContent.ACCESS_POINT, alice);
        helper.setBlock(CABLE, ModContent.COPPER_CABLE);
        helper.setBlock(NIC, ModContent.NETWORK_INTERFACE);
        Network.service(helper).changeSettings(Network.pos(helper, AP),
                Map.of("ssid", SSID, "key", KEY, "range", "20"));
        TestComputers.boot(helper, COMPUTER, "computer_advanced", SLOW);
        helper.setBlock(CHEST, Blocks.CHEST);
        var mine = new ItemStack(ModContent.CELLPHONE);
        var theirs = new ItemStack(ModContent.CELLPHONE);
        alice.getInventory().setItem(0, mine);
        bob.getInventory().setItem(0, theirs);
        var a = new UUID[1];
        var b = new UUID[1];
        var address = new String[1];
        var ring = (Runnable) () -> cells().dial(bob, b[0], "ip:" + address[0]);
        var answer = (Runnable) () -> cells().answer(alice, a[0], cells().state(alice, a[0]).call().callId());
        var talking = (Runnable) () -> helper.assertTrue(call(alice, a[0]).equals(PhoneState.ACTIVE.code())
                && call(bob, b[0]).equals(PhoneState.ACTIVE.code()), "not talking: " + call(alice, a[0]) + " "
                        + call(bob, b[0]));
        var ringing = (Runnable) () -> helper.assertTrue(
                call(alice, a[0]).equals(PhoneState.RINGING_IN.code()), "not ringing: " + call(alice, a[0]));
        var over = (Runnable) () -> helper.assertTrue(!call(bob, b[0]).equals(PhoneState.ACTIVE.code()),
                "Bob is still talking");

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, COMPUTER);
                    helper.assertTrue(label.startsWith("ready "), "server: " + label);
                    helper.assertTrue(CellphoneItem.id(mine) != null && CellphoneItem.id(theirs) != null, "no id");
                }))
                .thenExecute(() -> {
                    a[0] = CellphoneItem.id(mine);
                    b[0] = CellphoneItem.id(theirs);
                    cells().join(alice, a[0], SSID, KEY);
                    cells().join(bob, b[0], SSID, KEY);
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(cells().state(alice, a[0]).online()
                        && cells().state(bob, b[0]).online(), "not online")))
                // A slow site: the phone says it is loading, then that the site took too long.
                .thenExecute(() -> cells().navigate(alice, a[0], "http://"
                        + TestComputers.label(helper, COMPUTER).substring(6) + "/"))
                .thenIdle(40)
                .thenExecute(() -> helper.assertTrue(cells().web(alice, a[0]).loading(), "not loading"))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var web = cells().web(alice, a[0]);
                    helper.assertTrue(!web.loading() && web.page() != null && "timeout".equals(web.page().error()),
                            "slow site: loading=" + web.loading() + " "
                                    + (web.page() == null ? "no page" : web.page().error()));
                }))
                .thenExecute(() -> {
                    address[0] = cells().state(alice, a[0]).address().replaceFirst("/.*", "");
                    cells().saveContact(alice, a[0], new PhoneData.Contact(0, "Ann", "101", ""));
                    ring.run();
                })
                .thenWaitUntil(LuaPacing.paced(ringing))
                .thenExecute(answer)
                .thenWaitUntil(LuaPacing.paced(talking))
                // Put away in a chest in the middle of the call.
                .thenExecute(() -> {
                    ((Container) helper.getLevel().getBlockEntity(helper.absolutePos(CHEST))).setItem(0, mine);
                    alice.getInventory().setItem(0, ItemStack.EMPTY);
                })
                .thenWaitUntil(LuaPacing.paced(over))
                .thenExecute(() -> {
                    helper.assertTrue(!held(alice, a[0]), "a phone in a chest still answers its screen");
                    var chest = (Container) helper.getLevel().getBlockEntity(helper.absolutePos(CHEST));
                    alice.getInventory().setItem(0, chest.removeItem(0, 1));
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(held(alice, a[0])
                        && cells().state(alice, a[0]).online(), "not on again")))
                .thenExecute(() -> {
                    helper.assertTrue(cells().contacts(alice, a[0]).size() == 1, "contacts");
                    helper.assertTrue(cells().recents(alice, a[0]).size() == 1
                            && cells().recents(alice, a[0]).getFirst().answered(), "the call is not in the recents");
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    address[0] = cells().state(alice, a[0]).address().replaceFirst("/.*", "");
                    ring.run();
                })
                .thenWaitUntil(LuaPacing.paced(ringing))
                .thenExecute(answer)
                .thenWaitUntil(LuaPacing.paced(talking))
                // Its holder dies.
                .thenExecute(() -> alice.kill())
                .thenWaitUntil(LuaPacing.paced(over))
                .thenExecute(() -> {
                    helper.assertTrue(!held(alice, a[0]), "the dead still hold it");
                    // Whoever picks it up has the phone with what is on it.
                    var around = new AABB(helper.absolutePos(new BlockPos(1, 2, 3))).inflate(8);
                    var dropped = helper.getLevel().getEntities(EntityType.ITEM, around,
                            (ItemEntity item) -> a[0].equals(CellphoneItem.id(item.getItem())));
                    helper.assertTrue(dropped.size() == 1, "dropped phones: " + dropped.size());
                    bob.getInventory().setItem(1, dropped.getFirst().getItem().copy());
                    dropped.getFirst().discard();
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(held(bob, a[0]), "not Bob's")))
                .thenExecute(() -> {
                    helper.assertTrue(cells().contacts(bob, a[0]).size() == 1, "contacts");
                    helper.assertTrue(cells().recents(bob, a[0]).size() == 2, "recents");
                    helper.assertTrue(cells().state(bob, a[0]).call() == null
                            || !cells().state(bob, a[0]).call().state().equals(PhoneState.ACTIVE.code()),
                            "the call came with the phone");
                    bob.getInventory().clearContent();
                    alice.leave();
                    bob.leave();
                    Network.clear(helper, ROUTER, AP, CABLE, NIC, COMPUTER, CHEST);
                })
                .thenSucceed();
    }
}
