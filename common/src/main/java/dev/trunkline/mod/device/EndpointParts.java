package dev.trunkline.mod.device;

import dev.trunkline.core.device.VaultBook;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.fax.FaxBlockEntity;
import dev.trunkline.mod.net.Positions;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * The parts of the endpoints: desk phone, fax machine and locker, and the things in their slots.
 *
 * <p>Owner: endpoints. A device for which nothing is added here drops plain, as before.
 */
final class EndpointParts {
    private EndpointParts() {
    }

    /** Adds the parts of the block entity at {@code pos} to {@code parts}. */
    static void add(ServerLevel level, BlockPos pos, BlockEntity entity, List<DeviceState> parts) {
        if (entity instanceof dev.trunkline.mod.locker.LockerBlockEntity locker) {
            parts.add(locker.vaultPart());
        } else if (entity instanceof DeviceBlockEntity device
                && (device.type() == DeviceType.PHONE || device.type() == DeviceType.FAX)) {
            // The number first: a fax machine's book is put back once its telephone is there.
            parts.add(new LinePart(Positions.node(level, pos), device));
            if (device instanceof FaxBlockEntity fax) parts.add(fax.vaultPart());
        }
    }

    /**
     * A record is gone for good. Nothing of the endpoints is left in the world under its last position: a fax
     * machine's book went when the block did. What is at that position now is another device's.
     */
    static void discard(MinecraftServer server, VaultBook.Entry<DeviceRecord> erased) {
    }
}
