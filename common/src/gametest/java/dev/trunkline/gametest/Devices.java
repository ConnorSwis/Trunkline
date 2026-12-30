package dev.trunkline.gametest;

import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.gui.phone.DeskView;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhoneScreens;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;

/** Placing owned devices and using the screen of a phone block. */
final class Devices {
    private Devices() {
    }

    static void place(GameTestHelper helper, BlockPos pos, Block block, ServerPlayer owner) {
        helper.setBlock(pos, block);
        var entity = (DeviceBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(pos));
        entity.setOwner(owner.getUUID());
        Network.service(helper).blockPlaced(helper.getLevel(), helper.absolutePos(pos), (NetworkBlock) block,
                owner.getUUID());
    }

    /**
     * Sets a placed router to "Plain router": each side is its own network. A newly placed router is a home router,
     * whose sides are one network with one route out (docs/HANDBOOK.md, "Home routers and lines").
     */
    static void plainRouter(GameTestHelper helper, BlockPos pos) {
        Network.service(helper).changeSettings(Network.pos(helper, pos), Map.of(DeviceSettings.ROLE, "routed"));
    }

    /** Uses a phone block: what its screen shows. */
    static DeskView open(GameTestHelper helper, ServerPlayer player, BlockPos pos) {
        return screens(helper).openDesk(player, helper.absolutePos(pos));
    }

    /** An action as the phone block's open screen would send it. */
    static PhoneScreens.Outcome act(GameTestHelper helper, ServerPlayer player, BlockPos pos, PhoneAction action) {
        return screens(helper).deskAct(player, helper.absolutePos(pos), 0, action);
    }

    static PhoneScreens screens(GameTestHelper helper) {
        return PhoneScreens.of(helper.getLevel().getServer());
    }
}
