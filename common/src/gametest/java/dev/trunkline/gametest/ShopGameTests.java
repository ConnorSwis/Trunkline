package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.demo.DemoManager;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.cell.web.WebApps;
import dev.trunkline.mod.cell.web.WebBrowser;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * examples/business: a bank and a shop with real chests. A phone on the demonstration's Wi-Fi deposits money, buys
 * apples, says yes to the payment, and the apples move from the shop's stock chest to its pickup chest.
 */
public final class ShopGameTests {
    private static final BlockPos ORIGIN = new BlockPos(6400, 120, 6000);
    private static final String BANK = "shop-bank.craft";
    private static final String SHOP = "shop-goods.craft";
    private static final String PASSWORD = "buyer-secret";
    /** The shop's computer on top of the router, stock above it and the pickup chest behind. */
    private static final BlockPos SHOP_NIC = ORIGIN.offset(1, 1, 2);
    private static final BlockPos SHOP_AT = ORIGIN.offset(0, 1, 2);
    private static final BlockPos STOCK = SHOP_AT.above();
    private static final BlockPos PICKUP = SHOP_AT.south();
    private static final BlockPos BANK_NIC = ORIGIN.offset(16, 0, 3);
    private static final BlockPos BANK_AT = ORIGIN.offset(16, 1, 3);
    private static final BlockPos VAULT = BANK_AT.above();
    private static final BlockPos COUNTER = BANK_AT.south();

    private static void set(GameTestHelper helper, BlockPos pos, Block block) {
        helper.getLevel().setBlockAndUpdate(pos, block.defaultBlockState());
    }

    private static void force(GameTestHelper helper, boolean forced) {
        for (int x = (ORIGIN.getX() - 2) >> 4; x <= (ORIGIN.getX() + 16) >> 4; x++) {
            for (int z = (ORIGIN.getZ() - 2) >> 4; z <= (ORIGIN.getZ() + 14) >> 4; z++) {
                helper.getLevel().setChunkForced(x, z, forced);
            }
        }
    }

    private static Container chest(GameTestHelper helper, BlockPos pos) {
        return (Container) helper.getLevel().getBlockEntity(pos);
    }

    private static int apples(GameTestHelper helper, BlockPos pos) {
        var chest = chest(helper, pos);
        var count = 0;
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            if (chest.getItem(slot).is(Items.APPLE)) count += chest.getItem(slot).getCount();
        }
        return count;
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 10 * LuaPacing.TIMEOUT_TICKS, batch = "shop_example")
    public void aPhoneBuysApplesFromAShopWithRealChests(GameTestHelper helper) {
        var level = helper.getLevel();
        force(helper, true);
        var demo = new DemoManager(Network.service(helper));
        if (demo.built()) helper.assertTrue(PlanGameTests.command(helper, "trunkline demo remove"), "old one");
        helper.assertTrue(PlanGameTests.command(helper, "trunkline demo build " + ORIGIN.getX() + " "
                + ORIGIN.getY() + " " + ORIGIN.getZ()), "not built");
        var built = new DemoManager(Network.service(helper));
        var bank = "https://" + BANK;
        var shop = "https://" + SHOP + "/";
        var phone = new PlanGameTests.Phone(helper);
        var item = new ItemStack(ModContent.CELLPHONE);
        var bankComputer = new int[1];
        var shopComputer = new int[1];
        var request = new String[1];
        var waiting = new String[1];

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var failing = built.status().stream().filter(line -> !line.ok()).toList();
                    helper.assertTrue(failing.isEmpty(), "not ready: " + failing);
                }))
                .thenExecute(() -> {
                    set(helper, SHOP_NIC, ModContent.NETWORK_INTERFACE);
                    set(helper, BANK_NIC, ModContent.NETWORK_INTERFACE);
                    for (var pos : List.of(VAULT, COUNTER, STOCK, PICKUP)) set(helper, pos, Blocks.CHEST);
                    chest(helper, STOCK).setItem(0, new ItemStack(Items.APPLE, 16));
                    bankComputer[0] = TestComputers.boot(helper, PlanGameTests.relative(helper, BANK_AT), "computer_normal",
                            PlanGameTests.startup(BANK, "/business/bank/bank.lua", "/etc/bank.cfg", "{ domain = '"
                                    + BANK + "', name = 'Test Bank', vault = 'top', counter = 'back',"
                                    + " unit = 'emeralds', money = { { item = 'minecraft:emerald', value = 1 } },"
                                    + " accounts = { buyer = '" + PASSWORD + "', shop = 'shop-secret' } }"));
                    shopComputer[0] = TestComputers.boot(helper, PlanGameTests.relative(helper, SHOP_AT), "computer_normal",
                            PlanGameTests.startup(SHOP, "/business/shop/shop.lua", "/etc/shop.cfg", "{ domain = '"
                                    + SHOP + "', name = 'Test Shop', bank = '" + BANK + "', account = 'shop',"
                                    + " unit = 'emeralds', stock = 'top', pickup = 'back', goods = { { item ="
                                    + " 'minecraft:apple', name = 'Apples', count = 4, price = 3 } } }"));
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    Network.expectLabel(helper, PlanGameTests.relative(helper, BANK_AT), "ready");
                    Network.expectLabel(helper, PlanGameTests.relative(helper, SHOP_AT), "ready");
                }))
                .thenExecute(() -> {
                    phone.player = Players.join(helper, "shop-buyer", BlockPos.ZERO);
                    var at = Vec3.atBottomCenterOf(built.position("access-point").north());
                    phone.player.moveTo(at.x, at.y, at.z, 0, 0);
                    phone.player.getInventory().setItem(0, item);
                })
                .thenWaitUntil(() -> helper.assertTrue(CellphoneItem.id(item) != null, "no id"))
                .thenExecute(() -> {
                    phone.id = CellphoneItem.id(item);
                    phone.cells().join(phone.player, phone.id, "Trunkline-Demo", "");
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    try {
                        helper.assertTrue(phone.cells().state(phone.player, phone.id).address() != null, "no address");
                    } catch (dev.trunkline.core.engine.NetException e) {
                        throw new AssertionError(e.code);
                    }
                }))
                // Money in at the bank's counter.
                .thenExecute(() -> phone.open(bank + "/counter"))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("name=password")))
                .thenExecute(() -> phone.submit(Map.of("name", "buyer", "password", PASSWORD)))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("number on the bank's screen")))
                .thenExecute(() -> {
                    chest(helper, COUNTER).setItem(0, new ItemStack(Items.EMERALD, 10));
                    var number = TestComputers.read(helper, bankComputer[0], "srv/bank/counter").strip();
                    phone.submit(Map.of("code", number));
                })
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("In the counter")))
                .thenExecute(() -> phone.submit(Map.of("seen", phone.field("seen"))))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("Deposited 10")))
                .thenExecute(() -> phone.open(bank + "/link"))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("Link this phone")))
                .thenExecute(() -> phone.cells().apps(phone.player, phone.id, new AppsAction.Look(
                        phone.cells().web(phone.player, phone.id).page().url())))
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(WebApps.get(level.getServer())
                        .view(phone.player, phone.id, false).offer().host().equals(BANK), "no offer: " + phone.seen())))
                .thenExecute(() -> {
                    phone.cells().apps(phone.player, phone.id, new AppsAction.Take(BANK, false));
                    request[0] = phone.confirm();
                })
                .thenWaitUntil(LuaPacing.paced(() -> phone.sheet("ready", "Link this phone to the account buyer")))
                .thenExecute(() -> phone.cells().answerConfirm(phone.player, phone.id, request[0], true, "", e -> {
                }))
                .thenWaitUntil(LuaPacing.paced(() -> phone.sheet("done", null)))
                .thenIdle(WebBrowser.RATE_WINDOW_TICKS)
                // The shop: buy, which leads to the bank.
                .thenExecute(() -> phone.open(shop))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("Apples.*4 left")))
                .thenExecute(() -> phone.submit(Map.of("good", "1")))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("Pay shop.*3 emeralds.*name=pay")))
                .thenExecute(() -> phone.submit(Map.of("pay", "yes")))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("/wait")))
                .thenExecute(() -> waiting[0] = phone.cells().web(phone.player, phone.id).page().url())
                // A phone loads only so many pages in a time.
                .thenIdle(WebBrowser.RATE_WINDOW_TICKS)
                .thenExecute(() -> phone.open(bank + "/approvals"))
                .thenWaitUntil(LuaPacing.paced(() -> phone.page("Waiting for your yes.*/approvals")))
                .thenExecute(() -> request[0] = phone.confirm())
                .thenWaitUntil(LuaPacing.paced(() -> phone.sheet("ready", "To shop\n3 emeralds")))
                .thenExecute(() -> phone.cells().answerConfirm(phone.player, phone.id, request[0], true, "", e -> {
                }))
                .thenWaitUntil(LuaPacing.paced(() -> phone.sheet("done", null)))
                .thenIdle(WebBrowser.RATE_WINDOW_TICKS)
                .thenExecute(() -> {
                    helper.assertTrue(apples(helper, PICKUP) == 0, "handed over before the shop heard of the payment");
                    phone.open(waiting[0]);
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    phone.page("Continue");
                    helper.assertTrue(phone.link("/done") != null, "no way back: " + phone.seen());
                }))
                .thenExecute(() -> phone.open(phone.link("/done")))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    helper.assertTrue(apples(helper, PICKUP) == 4, "pickup: " + apples(helper, PICKUP) + " " + phone.seen());
                    helper.assertTrue(apples(helper, STOCK) == 12, "stock: " + apples(helper, STOCK));
                }))
                .thenExecute(() -> {
                    WebApps.get(level.getServer()).forget(phone.id);
                    phone.player.getInventory().clearContent();
                    phone.player.leave();
                    for (var pos : List.of(STOCK, PICKUP, VAULT, COUNTER)) chest(helper, pos).clearContent();
                    for (var pos : List.of(STOCK, PICKUP, SHOP_AT, SHOP_NIC, VAULT, COUNTER, BANK_AT, BANK_NIC)) {
                        set(helper, pos, Blocks.AIR);
                    }
                    helper.assertTrue(PlanGameTests.command(helper, "trunkline demo remove"), "not removed");
                    force(helper, false);
                })
                .thenSucceed();
    }
}
