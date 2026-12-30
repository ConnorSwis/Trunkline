package dev.trunkline.mod.voice;

import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.net.Positions;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NumericTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;

/** The running server, as the voice layer sees it. */
final class MinecraftVoiceWorld implements VoiceWorld {
    private final MinecraftServer server;

    MinecraftVoiceWorld(MinecraftServer server) {
        this.server = server;
    }

    @Override
    public Map<UUID, Where> players() {
        var out = new HashMap<UUID, Where>();
        for (var player : server.getPlayerList().getPlayers()) {
            out.put(player.getUUID(), new Where(player.level().dimension().location().toString(), player.getX(),
                    player.getY(), player.getZ(), player.isAlive() && !player.isSpectator()));
        }
        return out;
    }

    @Override
    public boolean carriesPocket(UUID id, int computerId) {
        if (computerId >= dev.trunkline.core.phone.Phones.HANDHELD_HOSTS) {
            var cells = dev.trunkline.mod.cell.CellService.current();
            return cells != null && cells.carries(id, computerId);
        }
        var player = server.getPlayerList().getPlayer(id);
        if (player == null) return false;
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (isPocket(inventory.getItem(slot), computerId)) return true;
        }
        return isPocket(player.containerMenu.getCarried(), computerId);
    }

    /** Reads CC: Tweaked's item component by its registry name; its class is not part of the public API. */
    private boolean isPocket(ItemStack stack, int computerId) {
        if (stack.isEmpty()) return false;
        var item = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (!item.getNamespace().equals("computercraft") || !item.getPath().startsWith("pocket_computer_")) {
            return false;
        }
        var type = BuiltInRegistries.DATA_COMPONENT_TYPE.get(
                ResourceLocation.fromNamespaceAndPath("computercraft", "computer_id"));
        if (type == null) return false;
        for (var component : stack.getComponents()) {
            if (component.type() != type) continue;
            var encoded = component.encodeValue(server.registryAccess().createSerializationContext(NbtOps.INSTANCE));
            return encoded.result().orElse(null) instanceof NumericTag number && number.getAsInt() == computerId;
        }
        return false;
    }

    @Override
    public Object level(String dim) {
        return server.getLevel(Positions.dimension(new NodePos(dim, 0, 0, 0)));
    }
}
