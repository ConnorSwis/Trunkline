package dev.trunkline.mod.upgrade;

import dan200.computercraft.api.peripheral.IPeripheral;
import dan200.computercraft.api.turtle.AbstractTurtleUpgrade;
import dan200.computercraft.api.turtle.ITurtleAccess;
import dan200.computercraft.api.turtle.ITurtleUpgrade;
import dan200.computercraft.api.turtle.TurtleSide;
import dan200.computercraft.api.turtle.TurtleUpgradeType;
import dan200.computercraft.api.upgrades.UpgradeType;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.net.Positions;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

public final class WirelessNicTurtleUpgrade extends AbstractTurtleUpgrade {
    public WirelessNicTurtleUpgrade(ItemStack stack) {
        super(TurtleUpgradeType.PERIPHERAL, WirelessNicPocketUpgrade.ADJECTIVE, stack);
    }

    @Override
    public UpgradeType<? extends ITurtleUpgrade> getType() {
        return ModContent.TURTLE_NIC;
    }

    @Override
    public IPeripheral createPeripheral(ITurtleAccess turtle, TurtleSide side) {
        var device = WirelessNic.read(turtle.getUpgradeData(side));
        if (device == null || !(turtle.getLevel() instanceof ServerLevel level)) return null;
        // The turtle learns its player after its upgrades are made, so it is asked later.
        return new NicUpgradePeripheral(device, Positions.node(level, turtle.getPosition()), () -> owner(turtle));
    }

    /** CC: Tweaked's stand-in for a turtle which no player placed. */
    private static final String NO_PLAYER = "0d0c4ca0-4ff1-11e4-916c-0800200c9a66";

    private static String owner(ITurtleAccess turtle) {
        var profile = turtle.getOwningPlayer();
        var id = profile == null || profile.getId() == null ? "" : profile.getId().toString();
        return id.equals(NO_PLAYER) ? "" : id;
    }

    @Override
    public void update(ITurtleAccess turtle, TurtleSide side) {
        if (!(turtle.getPeripheral(side) instanceof NicUpgradePeripheral nic)
                || !(turtle.getLevel() instanceof ServerLevel level)) {
            return;
        }
        nic.moved(Positions.node(level, turtle.getPosition()));
        if (!nic.device().equals(WirelessNic.stored(turtle.getUpgradeData(side)))) {
            turtle.setUpgradeData(side, WirelessNic.write(nic.device()));
        }
    }

    @Override
    public DataComponentPatch getUpgradeData(ItemStack stack) {
        return WirelessNic.fromItem(stack);
    }

    @Override
    public DataComponentPatch getPersistedData(DataComponentPatch upgradeData) {
        var device = WirelessNic.stored(upgradeData);
        return device == null ? DataComponentPatch.EMPTY : WirelessNic.write(device);
    }

    @Override
    public boolean isItemSuitable(ItemStack stack) {
        return stack.is(getCraftingItem().getItem());
    }
}
