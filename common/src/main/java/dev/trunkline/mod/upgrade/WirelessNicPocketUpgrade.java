package dev.trunkline.mod.upgrade;

import dan200.computercraft.api.peripheral.IPeripheral;
import dan200.computercraft.api.pocket.AbstractPocketUpgrade;
import dan200.computercraft.api.pocket.IPocketAccess;
import dan200.computercraft.api.pocket.IPocketUpgrade;
import dan200.computercraft.api.upgrades.UpgradeData;
import dan200.computercraft.api.upgrades.UpgradeType;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.net.Positions;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import java.util.function.Supplier;

public final class WirelessNicPocketUpgrade extends AbstractPocketUpgrade {
    public static final String ADJECTIVE = "upgrade.trunkline.wireless_nic.adjective";

    public WirelessNicPocketUpgrade(ItemStack stack) {
        super(ADJECTIVE, stack);
    }

    @Override
    public UpgradeType<? extends IPocketUpgrade> getType() {
        return ModContent.POCKET_NIC;
    }

    @Override
    public IPeripheral createPeripheral(IPocketAccess access) {
        var device = WirelessNic.read(access.getUpgrade().data());
        if (device == null) return null;
        return new NicUpgradePeripheral(device,
                Positions.node(access.getLevel(), BlockPos.containing(access.getPosition())), holder(access));
    }

    /** Who holds it now, kept as text: the computer asks from its own thread. */
    private static Supplier<String> holder(IPocketAccess access) {
        var holder = access.getEntity() instanceof Player player ? player.getUUID().toString() : "";
        return () -> holder;
    }

    @Override
    public void update(IPocketAccess access, IPeripheral peripheral) {
        if (!(peripheral instanceof NicUpgradePeripheral nic)) return;
        nic.moved(Positions.node(access.getLevel(), BlockPos.containing(access.getPosition())));
        nic.heldBy(holder(access).get());
        var upgrade = access.getUpgrade();
        if (upgrade != null && !nic.device().equals(WirelessNic.stored(upgrade.data()))) {
            access.setUpgrade(UpgradeData.of(upgrade.holder(), WirelessNic.write(nic.device())));
        }
    }

    @Override
    public DataComponentPatch getUpgradeData(ItemStack stack) {
        return WirelessNic.fromItem(stack);
    }

    @Override
    public boolean isItemSuitable(ItemStack stack) {
        return stack.is(getCraftingItem().getItem());
    }
}
