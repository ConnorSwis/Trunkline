package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import java.util.Map;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Radio range, the wireless upgrades on a real turtle and pocket computer, and backbone links. */
public final class WirelessGameTests {
    /** Lists the radio networks in reach, the address and the peripheral, and joins when told to. */
    private static final String RADIO = """
            local function report()
              local nic = peripheral.find('trunkline_nic')
              local eth = trunkline.interfaces().wlan0
              if not (nic and eth) then return 'no radio' end
              assert(nic.info().deviceId == eth.deviceId, 'device id')
              local names = {}
              for _, n in ipairs(trunkline.networks('wlan0')) do
                if n.ssid:sub(1, 3) == 'rt-' then names[#names + 1] = n.ssid end
              end
              table.sort(names)
              if names[1] == 'rt-near' and not eth.address then
                assert(select(2, trunkline.join('wlan0', 'rt-near', 'wrong key')) ~= nil)
                assert(trunkline.join('wlan0', 'rt-near', 'sesame'))
              end
              local status = nic.info()
              return table.concat(names, ',') .. ' ' .. tostring(eth.address ~= nil) .. ' ' .. tostring(status.linked)
            end
            while true do local ok, r = pcall(report) os.setComputerLabel(tostring(r)) sleep(0.25) end
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void radioReachesOnlySoFarAndMastsCarryItFurther(GameTestHelper helper) {
        var turtle = new BlockPos(1, 2, 1);
        var near = new BlockPos(1, 2, 12);
        var router = new BlockPos(2, 2, 12);
        var far = new BlockPos(1, 2, 60);
        var tower = new BlockPos(150, 2, 1);
        var mast = tower.above();
        var service = Network.service(helper);
        helper.setBlock(near, ModContent.ACCESS_POINT);
        helper.setBlock(router, ModContent.ROUTER);
        helper.setBlock(far, ModContent.ACCESS_POINT);
        helper.setBlock(tower, ModContent.RADIO_TOWER);
        service.changeSettings(Network.pos(helper, near), Map.of("ssid", "rt-near", "key", "sesame"));
        service.changeSettings(Network.pos(helper, far), Map.of("ssid", "rt-far"));
        service.changeSettings(Network.pos(helper, tower), Map.of("channel", "rt-tower"));

        var upgrade = new CompoundTag();
        upgrade.putString("id", "trunkline:wireless_nic");
        var tag = new CompoundTag();
        tag.put("RightUpgrade", upgrade);
        TestComputers.boot(helper, turtle, "turtle_normal", RADIO, tag);

        helper.startSequence()
                // In range of the near access point only, and an address from the router behind it.
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, turtle, "rt-near true true")))
                .thenExecute(() -> {
                    helper.assertTrue(engine(helper).clients(Network.pos(helper, near)).size() == 1, "client count");
                    helper.setBlock(mast, ModContent.TOWER_MAST);
                })
                .thenWaitUntil(LuaPacing.paced(
                        () -> Network.expectLabel(helper, turtle, "rt-near,rt-tower true true")))
                .thenExecute(() -> helper.destroyBlock(mast))
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, turtle, "rt-near true true")))
                // Out of range of everything: nothing is listed and the link is down (the lease itself is kept).
                .thenExecute(() -> helper.destroyBlock(near))
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, turtle, " true false")))
                .thenExecute(() -> Network.clear(helper, turtle, router, far, tower))
                .thenSucceed();
    }

    private static dev.trunkline.core.engine.NetEngine engine(GameTestHelper helper) {
        return Network.engine(helper);
    }

    static ItemStack stack(GameTestHelper helper, String text) {
        try {
            var result = new ItemParser(helper.getLevel().registryAccess())
                    .parse(new com.mojang.brigadier.StringReader(text));
            var stack = new ItemStack(result.item());
            stack.applyComponents(result.components());
            return stack;
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final String POCKET = """
            local function report()
              local eth = trunkline.interfaces().wlan0
              if not eth then return 'no radio' end
              if not eth.address then
                trunkline.join('wlan0', 'pk-net')
                return 'joining'
              end
              local state = trunkline.phoneState()
              if not configured then
                configured = assert(trunkline.phoneConfigure({number = '200'}))
              end
              return 'ready ' .. eth.address
            end
            while true do local ok, r = pcall(report) os.setComputerLabel(tostring(r)) sleep(0.25) end
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 3000)
    public void pocketPhoneIsAnsweredOnlyByItsHolderTypingThePrompt(GameTestHelper helper) {
        var ap = new BlockPos(1, 2, 3);
        var router = new BlockPos(2, 2, 3);
        var cable = new BlockPos(3, 2, 3);
        var phone = new BlockPos(4, 2, 3);
        var holder = Players.join(helper, "holder", new BlockPos(1, 2, 1));
        var caller = Players.join(helper, "caller", new BlockPos(4, 2, 5));
        var service = Network.service(helper);
        Devices.place(helper, ap, ModContent.ACCESS_POINT, caller);
        Devices.place(helper, router, ModContent.ROUTER, caller);
        helper.setBlock(cable, ModContent.COPPER_CABLE);
        Devices.place(helper, phone, ModContent.PHONE, caller);
        service.changeSettings(Network.pos(helper, ap), Map.of("ssid", "pk-net"));

        int id = TestComputers.create(helper, POCKET);
        var pocket = stack(helper, "computercraft:pocket_computer_normal[computercraft:computer_id=" + id
                + ",computercraft:pocket_upgrade={id:\"trunkline:wireless_nic\"}]");
        holder.getInventory().setItem(0, pocket);
        // The mock player has no client, so the item is ticked here, as its inventory would.
        var carried = new boolean[] { true };
        helper.onEachTick(() -> {
            if (carried[0]) pocket.inventoryTick(helper.getLevel(), holder, 0, true);
        });
        pocket.use(helper.getLevel(), holder, InteractionHand.MAIN_HAND);

        var address = new String[1];
        var dropped = new net.minecraft.world.entity.item.ItemEntity[1];
        var answer = new String[1];
        var engine = service.engine();
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = engine.phones().config(id);
                    helper.assertTrue(label != null, "the pocket phone is not configured yet");
                    var wlan = engine.host(id).interfaces().stream().filter(i -> i.name().equals("wlan0")).findFirst();
                    helper.assertTrue(wlan.isPresent() && wlan.get().address() != null, "no address");
                    address[0] = wlan.get().address().address().toString();
                }))
                .thenExecute(() -> {
                    Devices.open(helper, caller, phone);
                    helper.assertTrue(Devices.act(helper, caller, phone,
                            new dev.trunkline.mod.gui.phone.PhoneAction.Dial("ip:" + address[0])).ok(), "dial");
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var found = holder.buttons().stream().filter(c -> c.startsWith("/trunkline phone answer ")).findFirst();
                    helper.assertTrue(found.isPresent(), "no prompt: " + holder.messages);
                    answer[0] = found.get().substring(1);
                    helper.assertTrue(holder.buttons().stream().anyMatch(c -> c.startsWith("/trunkline phone decline ")),
                            "no decline button");
                }))
                .thenExecute(() -> {
                    var server = helper.getLevel().getServer();
                    helper.assertTrue(!caller.type(answer[0]), "another player used the prompt");
                    // Run on the holder's behalf by the console: not the holder's own action.
                    server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                            "execute as " + holder.getGameProfile().getName() + " run " + answer[0]);
                    helper.assertTrue(engine.phones().status(id).state()
                            == dev.trunkline.core.phone.PhoneState.RINGING_IN, "answered on the holder's behalf");
                    helper.assertTrue(!holder.type("trunkline phone answer 0123456789abcdef01234567"), "made-up token");
                    helper.assertTrue(holder.type(answer[0]), "the holder's own command failed");
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var calls = engine.phones().activeCalls().stream()
                            .filter(c -> c.first().hostId() == id || c.second().hostId() == id).toList();
                    helper.assertTrue(calls.size() == 1 && calls.getFirst().consented(), "calls: " + calls);
                    helper.assertTrue(holder.getUUID().equals(service.phones().playerOf(id)), "who holds it");
                }))
                .thenExecute(() -> {
                    // The pocket computer leaves the holder's hands: the microphone closes.
                    holder.getInventory().removeItemNoUpdate(0);
                    carried[0] = false;
                    dropped[0] = new net.minecraft.world.entity.item.ItemEntity(helper.getLevel(), holder.getX(),
                            holder.getY(), holder.getZ() + 1, pocket);
                    dropped[0].setPickUpDelay(10_000);
                    helper.getLevel().addFreshEntity(dropped[0]);
                })
                .thenWaitUntil(LuaPacing.paced(
                        () -> helper.assertTrue(!engine.phones().status(id).consented(), "still consented without a holder")))
                .thenExecute(() -> {
                    helper.assertTrue(!holder.type("trunkline phone hangup"), "hung up a phone no longer held");
                    engine.phones().hangup(id);
                    dropped[0].discard();
                    holder.leave();
                    caller.leave();
                    Network.clear(helper, ap, router, cable, phone);
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void pairedBackboneTerminalsCarryTraffic(GameTestHelper helper) {
        var leftNic = new BlockPos(1, 2, 1);
        var left = new BlockPos(0, 2, 1);
        var first = new BlockPos(2, 2, 1);
        var second = new BlockPos(2, 2, 6);
        var rightNic = new BlockPos(1, 2, 6);
        var right = new BlockPos(0, 2, 6);
        var owner = Players.join(helper, "linker", new BlockPos(3, 2, 3));
        var other = Players.join(helper, "meddler", new BlockPos(3, 2, 4));
        var engine = Network.engine(helper);
        // A new world's backbone links dimensions only; these two stand in one, as in an old world.
        var mode = engine.backboneBudget().mode();
        engine.backboneBudget().mode(dev.trunkline.core.engine.BackboneBudget.Mode.UNLIMITED);
        Devices.place(helper, first, ModContent.BACKBONE_TERMINAL, owner);
        Devices.place(helper, second, ModContent.BACKBONE_TERMINAL, owner);
        helper.setBlock(leftNic, ModContent.NETWORK_INTERFACE);
        helper.setBlock(rightNic, ModContent.NETWORK_INTERFACE);
        var configure = "while not trunkline.configure('eth0', {mode='static', address='%s/24'}) do sleep(0.1) end\n";
        TestComputers.boot(helper, left, configure.formatted("10.8.0.1"));
        TestComputers.boot(helper, right, configure.formatted("10.8.0.2") + """
                while true do
                  local id, code = trunkline.ping('10.8.0.1')
                  local result = 'down:' .. tostring(code)
                  if id then
                    repeat local _, got, ok, r = os.pullEvent('trunkline_ping') result = ok and 'up' or 'down:' .. r
                    until got == id
                  end
                  os.setComputerLabel(result)
                  sleep(0.25)
                end
                """);

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, right);
                    helper.assertTrue(label.startsWith("down:"), "before pairing: '" + label + "'");
                }))
                .thenExecute(() -> {
                    sneakUse(helper, other, first);
                    sneakUse(helper, other, second);
                    helper.assertTrue(engine.node(Network.pos(helper, first)).attribute("pair").isEmpty(),
                            "a stranger paired the terminals");
                    engine.limits().backboneEnabled = false;
                    try {
                        sneakUse(helper, owner, first);
                        sneakUse(helper, owner, second);
                        helper.assertTrue(engine.node(Network.pos(helper, first)).attribute("pair").isEmpty(),
                                "paired although turned off");
                    } finally {
                        engine.limits().backboneEnabled = true;
                    }
                    sneakUse(helper, owner, first);
                    sneakUse(helper, owner, second);
                    helper.assertTrue(engine.node(Network.pos(helper, first)).attribute("pair")
                            .equals(Network.pos(helper, second).toString()), "not paired");
                })
                .thenWaitUntil(LuaPacing.paced(() -> Network.expectLabel(helper, right, "up")))
                .thenExecute(() -> {
                    owner.standAt(helper, first.above());
                    var screens = Network.service(helper).screens();
                    var view = (dev.trunkline.mod.gui.screen.BackboneView) screens.open(owner, helper.absolutePos(first));
                    helper.assertTrue(view.paired(), "no unpair button");
                    helper.assertTrue(screens.act(owner, helper.absolutePos(first), view.revision(),
                            new dev.trunkline.mod.gui.screen.ScreenAction.Wireless(
                                    new dev.trunkline.mod.gui.screen.WirelessAction.Unpair())).ok(), "unpair");
                    helper.assertTrue(engine.node(Network.pos(helper, second)).attribute("pair").isEmpty(),
                            "the partner kept the link");
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, right);
                    helper.assertTrue(label.startsWith("down:"), "after unpairing: '" + label + "'");
                }))
                .thenExecute(() -> {
                    owner.leave();
                    other.leave();
                    engine.backboneBudget().mode(mode);
                    Network.clear(helper, left, leftNic, first, second, rightNic, right);
                })
                .thenSucceed();
    }

    private static void sneakUse(GameTestHelper helper, Players.Recorder player, BlockPos pos) {
        var stack = player.getMainHandItem().is(ModContent.NETWORK_ANALYZER) ? player.getMainHandItem()
                : new ItemStack(ModContent.NETWORK_ANALYZER);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        player.setShiftKeyDown(true);
        var at = helper.absolutePos(pos);
        stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false)));
        player.setShiftKeyDown(false);
    }
}
