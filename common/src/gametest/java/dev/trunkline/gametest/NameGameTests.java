package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.device.DeviceNames;
import dev.trunkline.mod.device.DevicePointer;
import dev.trunkline.mod.gui.Unlocks;
import dev.trunkline.mod.net.NotePackets;
import java.nio.charset.StandardCharsets;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;

/** The name a device has of its own, and the padlock lamp. */
public final class NameGameTests {
    private static final BlockPos AT = new BlockPos(3, 2, 3);

    private static Players.Recorder join(GameTestHelper helper, String name) {
        var player = Players.join(helper, name, new BlockPos(3, 2, 5));
        player.setGameMode(GameType.SURVIVAL);
        return player;
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aNameStaysWithItsDeviceWhenItIsMinedAndPlaced(GameTestHelper helper) {
        var owner = join(helper, "name-move");
        var level = helper.getLevel();
        var at = helper.absolutePos(AT);
        // A node with attributes, a router, a locker, and the two which are no nodes of the network.
        for (var block : java.util.List.of(ModContent.NETWORK_SWITCH, ModContent.ROUTER, ModContent.LOCKER,
                ModContent.PHONE, ModContent.SERVER_RACK, ModContent.SIGNAL_LAMP)) {
            var stack = new ItemStack(block);
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("Attic \u00A7kone"));
            Moves.put(helper, AT, stack, owner);
            var placed = DeviceNames.of(level.getBlockEntity(at));
            helper.assertTrue(placed.equals("Attic kone"), "from the anvil on " + block + ": '" + placed + "'");

            DeviceNames.set(level.getBlockEntity(at), "Cellar");
            var item = Moves.take(helper, AT);
            helper.assertTrue(item.get(DevicePointer.TYPE).label().equals("Cellar"),
                    "the item of " + block + " says " + item.get(DevicePointer.TYPE).label());
            Moves.put(helper, AT, item, owner);
            var back = DeviceNames.of(level.getBlockEntity(at));
            helper.assertTrue(back.equals("Cellar"), "after moving " + block + ": '" + back + "'");
            DeviceNames.set(level.getBlockEntity(at), "");
            Network.clear(helper, AT);
        }
        owner.leave();
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aLockedNameIsHidden(GameTestHelper helper) {
        var owner = join(helper, "name-lock-a");
        var other = join(helper, "name-lock-b");
        Devices.place(helper, AT, ModContent.NETWORK_SWITCH, owner);
        var service = Network.service(helper);
        var pos = helper.absolutePos(AT);
        var node = Network.pos(helper, AT);
        helper.assertTrue(NotePackets.rename(owner, pos, "Vault"), "the owner renames");
        helper.assertTrue(!NotePackets.rename(other, pos, "Mine"), "a visitor renamed");
        helper.assertTrue(NotePackets.note(other, pos).name().equals("Vault"), "open devices show their name");
        owner.setGameMode(net.minecraft.world.level.GameType.SPECTATOR);
        helper.assertTrue(!NotePackets.rename(owner, pos, "Ghost"), "a spectator renamed");
        owner.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        for (int i = 0; i < 10; i++) helper.assertTrue(NotePackets.room(other), "ten packets a second are taken");
        helper.assertTrue(!NotePackets.room(other), "an eleventh in the same second");
        helper.assertTrue(NotePackets.room(owner), "another player has room of their own");

        service.engine().setDevicePassword(node, "secret".getBytes(StandardCharsets.UTF_8));
        for (var player : java.util.List.of(owner, other)) {
            helper.assertTrue(NotePackets.note(player, pos).name().isEmpty(), "the note names a locked device");
            helper.assertTrue(DeviceNames.seen(service, player, node).isEmpty(), "a list names a locked device");
            helper.assertTrue(!NotePackets.rename(player, pos, "Taken"), "renamed while locked");
        }
        helper.assertTrue(DeviceNames.heard(service, 9401, node).isEmpty(), "a computer was told");
        Unlocks.setBy(service, owner, node);
        helper.assertTrue(NotePackets.note(owner, pos).name().equals("Vault"), "typed, so shown");
        helper.assertTrue(DeviceNames.seen(service, other, node).isEmpty(), "only for who typed it");
        service.engine().setDevicePassword(node, null);
        owner.leave();
        other.leave();
        Network.clear(helper, AT);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void thePadlockFollowsApproval(GameTestHelper helper) {
        var owner = join(helper, "name-padlock");
        var router = new BlockPos(1, 2, 3);
        var hub = new BlockPos(4, 2, 3);
        Devices.place(helper, router, ModContent.ROUTER, owner);
        Devices.place(helper, hub, ModContent.NETWORK_SWITCH, owner);
        var service = Network.service(helper);
        for (var at : java.util.List.of(router, hub)) {
            for (boolean on : new boolean[] {true, false}) {
                service.engine().setApproval(Network.pos(helper, at), on);
                service.lights().checkAll();
                helper.assertTrue(helper.getBlockState(at).getValue(DeviceStates.SECURED) == on,
                        "padlock at " + at + " with approval " + on);
            }
        }
        owner.leave();
        Network.clear(helper, router, hub);
        helper.succeed();
    }
}
