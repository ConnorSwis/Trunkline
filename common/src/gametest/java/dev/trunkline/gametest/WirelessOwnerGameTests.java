package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.security.ComputerRights;
import dev.trunkline.mod.ModContent;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.GameType;

/**
 * Whose a computer on a wireless card is: the player of the turtle, never the access point's owner; a turtle which
 * no player placed registers nothing.
 */
public final class WirelessOwnerGameTests {
    private static final String PROGRAM = """
            local ok, problem = pcall(function()
              trunkline.join('wlan0', 'wo-net')
              local net = require('trunkline.net')
              for _ = 1, 60 do if net.localAddress() then break end sleep(0.5) end
              local registry = require('trunkline.registry')
              local providers = require('trunkline.provider')
              local reply, code, message = registry.register('NAME.craft')
              if not OWNED then
                assert(reply == nil and code == 'denied' and message:find('belongs to no player', 1, true),
                  'domain: ' .. tostring(code) .. ' ' .. tostring(message))
                reply, code, message = providers.register('NAME')
                assert(reply == nil and code == 'denied', 'provider: ' .. tostring(code) .. ' ' .. tostring(message))
                return
              end
              assert(reply, message)
              local me = assert(providers.register('NAME'))
              local router = peripheral.find('trunkline_router')
              if router then assert(router.set({ provider = me.asn })) end
            end)
            local file = fs.open('/why', 'w') file.write(ok and '' or tostring(problem)) file.close()
            os.setComputerLabel(ok and 'done' or 'E')
            """;

    private static int turtle(GameTestHelper helper, BlockPos at, CompoundTag owner, String name) {
        var upgrade = new CompoundTag();
        upgrade.putString("id", "trunkline:wireless_nic");
        var tag = new CompoundTag();
        tag.put("RightUpgrade", upgrade);
        if (owner != null) tag.put("Owner", owner);
        return TestComputers.boot(helper, at, "turtle_normal",
                PROGRAM.replace("NAME", name).replace("OWNED", owner != null ? "true" : "false"), tag);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 3 * LuaPacing.TIMEOUT_TICKS, batch = "wireless_owner")
    public void aTurtleOnRadioRegistersForItsPlayerAndNobodyElse(GameTestHelper helper) {
        var router = new BlockPos(3, 2, 2);
        var mine = router.above();
        var lost = new BlockPos(3, 2, 5);
        var owner = Players.join(helper, "turtle-owner", new BlockPos(1, 2, 1));
        owner.setGameMode(GameType.SURVIVAL);
        Devices.place(helper, router, ModContent.ROUTER, owner);
        helper.setBlock(router.east(), ModContent.COPPER_CABLE);
        Devices.place(helper, router.east(2), ModContent.ACCESS_POINT, owner);
        helper.setBlock(router.west(), ModContent.COPPER_CABLE);
        helper.setBlock(router.west(2), ModContent.REGISTRY_NODE);
        Network.service(helper).changeSettings(Network.pos(helper, router.east(2)), Map.of("ssid", "wo-net"));
        var player = new CompoundTag();
        player.putLong("UpperId", owner.getUUID().getMostSignificantBits());
        player.putLong("LowerId", owner.getUUID().getLeastSignificantBits());
        player.putString("Name", "turtle-owner");
        var first = turtle(helper, mine, player, "turtleown");
        var second = turtle(helper, lost, null, "turtlelost");
        var engine = Network.engine(helper);
        engine.locked(() -> {
            engine.rights().set(engine.deviceId(Network.pos(helper, router)), first, Set.of(ComputerRights.SETTINGS));
            return null;
        });
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    for (var each : new int[] {first, second}) {
                        var at = each == first ? mine : lost;
                        var label = TestComputers.label(helper, at);
                        if (label.equals("E")) throw new AssertionError(TestComputers.read(helper, each, "why"));
                        helper.assertTrue(label.equals("done"), "turtle " + each + " at " + label);
                    }
                }))
                .thenExecute(() -> {
                    owner.leave();
                    Network.clear(helper, mine, lost, router.east(), router.east(2), router.west(), router.west(2),
                            router);
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 3 * LuaPacing.TIMEOUT_TICKS, batch = "wireless_owner_pocket")
    public void aPocketComputerRegistersForWhoeverHoldsIt(GameTestHelper helper) {
        var router = new BlockPos(3, 2, 2);
        var holder = Players.join(helper, "pocket-owner", new BlockPos(1, 2, 1));
        holder.setGameMode(GameType.SURVIVAL);
        Devices.place(helper, router, ModContent.ROUTER, holder);
        helper.setBlock(router.east(), ModContent.COPPER_CABLE);
        Devices.place(helper, router.east(2), ModContent.ACCESS_POINT, holder);
        helper.setBlock(router.west(), ModContent.COPPER_CABLE);
        helper.setBlock(router.west(2), ModContent.REGISTRY_NODE);
        Network.service(helper).changeSettings(Network.pos(helper, router.east(2)), Map.of("ssid", "wo-net"));
        int id = TestComputers.create(helper,
                PROGRAM.replace("NAME", "pocketown").replace("OWNED", "true"));
        var pocket = WirelessGameTests.stack(helper, "computercraft:pocket_computer_normal[computercraft:computer_id="
                + id + ",computercraft:pocket_upgrade={id:\"trunkline:wireless_nic\"}]");
        holder.getInventory().setItem(0, pocket);
        // The mock player has no client, so the item is ticked here, as its inventory would.
        helper.onEachTick(() -> {
            if (holder.getInventory().getItem(0) == pocket) pocket.inventoryTick(helper.getLevel(), holder, 0, true);
        });
        pocket.use(helper.getLevel(), holder, net.minecraft.world.InteractionHand.MAIN_HAND);
        var engine = Network.engine(helper);
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var why = TestComputers.read(helper, id, "why");
                    if (!why.isEmpty()) throw new AssertionError(why);
                    helper.assertTrue(engine.locked(() -> engine.registry().listings(engine.now())).stream()
                            .anyMatch(each -> each.name().equals("pocketown.craft")
                                    && each.player().equals(holder.getUUID().toString())), "not yet registered");
                }))
                .thenExecute(() -> {
                    holder.getInventory().clearContent();
                    holder.leave();
                    Network.clear(helper, router.east(), router.east(2), router.west(), router.west(2), router);
                })
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 3 * LuaPacing.TIMEOUT_TICKS, batch = "wireless_owner_hands")
    public void aPocketComputerHandedOnIsItsNewHoldersAtOnce(GameTestHelper helper) {
        var router = new BlockPos(3, 2, 2);
        var first = Players.join(helper, "pocket-first", new BlockPos(1, 2, 1));
        var second = Players.join(helper, "pocket-second", new BlockPos(1, 2, 3));
        first.setGameMode(GameType.SURVIVAL);
        second.setGameMode(GameType.SURVIVAL);
        Devices.place(helper, router, ModContent.ROUTER, first);
        helper.setBlock(router.east(), ModContent.COPPER_CABLE);
        Devices.place(helper, router.east(2), ModContent.ACCESS_POINT, first);
        helper.setBlock(router.west(), ModContent.COPPER_CABLE);
        helper.setBlock(router.west(2), ModContent.REGISTRY_NODE);
        Network.service(helper).changeSettings(Network.pos(helper, router.east(2)), Map.of("ssid", "wo-net"));
        int id = TestComputers.create(helper,
                "trunkline.join('wlan0', 'wo-net') while true do os.setComputerLabel('on') sleep(1) end");
        var pocket = WirelessGameTests.stack(helper, "computercraft:pocket_computer_normal[computercraft:computer_id="
                + id + ",computercraft:pocket_upgrade={id:\"trunkline:wireless_nic\"}]");
        first.getInventory().setItem(0, pocket);
        var holder = new net.minecraft.server.level.ServerPlayer[] {first};
        helper.onEachTick(() -> {
            if (holder[0] != null) pocket.inventoryTick(helper.getLevel(), holder[0], 0, true);
        });
        pocket.use(helper.getLevel(), first, net.minecraft.world.InteractionHand.MAIN_HAND);
        var engine = Network.engine(helper);
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(
                        engine.ownerOfHost(id).equals(first.getUUID().toString()), "not the first holder's")))
                .thenExecute(() -> {
                    first.getInventory().removeItemNoUpdate(0);
                    second.getInventory().setItem(0, pocket);
                    holder[0] = second;
                })
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(
                        engine.ownerOfHost(id).equals(second.getUUID().toString()), "not the new holder's")))
                // Laid down, it stays with who had it last.
                .thenExecute(() -> holder[0] = null)
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(engine.ownerOfHost(id).equals(second.getUUID().toString()), "forgotten");
                    second.getInventory().clearContent();
                    first.leave();
                    second.leave();
                    Network.clear(helper, router.east(), router.east(2), router.west(), router.west(2), router);
                })
                .thenSucceed();
    }
}
