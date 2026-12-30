package dev.trunkline.mod.device;

import dev.trunkline.core.device.VaultBook;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;

/** Which parts a device has: the network devices say theirs in one file, the endpoints in another. */
final class DeviceParts {
    private DeviceParts() {
    }

    static List<DeviceState> of(ServerLevel level, BlockPos pos, BlockEntity entity) {
        var out = new ArrayList<DeviceState>();
        NetworkParts.add(level, pos, entity, out);
        EndpointParts.add(level, pos, entity, out);
        if (entity instanceof dev.trunkline.mod.lamp.SignalLampBlockEntity lamp) out.add(lamp.vaultPart());
        if (entity instanceof dev.trunkline.mod.relay.NetworkRelayBlockEntity relay) out.add(relay.vaultPart());
        if (entity instanceof dev.trunkline.mod.tap.CableTapBlockEntity tap) out.add(tap.vaultPart());
        // A rack is not a node of the network, so its accent is kept here.
        if (entity instanceof dev.trunkline.mod.block.DeviceBlockEntity rack
                && rack.type() == dev.trunkline.mod.block.DeviceType.RACK) {
            out.add(new AccentPart(rack));
        }
        return out;
    }

    static void discard(MinecraftServer server, VaultBook.Entry<DeviceRecord> erased) {
        NetworkParts.discard(server, erased);
        EndpointParts.discard(server, erased);
    }
}
