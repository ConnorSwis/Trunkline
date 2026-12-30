package dev.trunkline.mod.device;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.block.NetworkBlock;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;

/** What the device blocks call: placing, removing, dropping and breaking, all through {@link DeviceVault}. */
public final class DeviceHooks {
    private DeviceHooks() {
    }

    /**
     * From {@code setPlacedBy}, before the placer is made the owner. True if the item carried a device which is now
     * back: its owner stays, and the caller does nothing more about the owner.
     */
    public static boolean placed(Level level, BlockPos pos, ItemStack stack) {
        var pointer = stack.get(DevicePointer.TYPE);
        return pointer != null && level instanceof ServerLevel server
                && DeviceVault.get(server.getServer()).claim(server, pos, pointer);
    }

    /** From {@code onRemove} of a really removed device, before anything of it is taken apart. */
    public static void removing(ServerLevel level, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof DeviceHolder) DeviceVault.get(level.getServer()).park(level, pos);
    }

    /** From {@code getDrops}: the one item of a configured device, or null for the block's loot table. */
    public static List<ItemStack> drops(BlockState state, LootParams.Builder params) {
        var entity = params.getOptionalParameter(LootContextParams.BLOCK_ENTITY);
        if (!(entity instanceof DeviceHolder) || !(entity.getLevel() instanceof ServerLevel level)) return null;
        var pointer = DeviceVault.get(level.getServer()).pointer(entity);
        return pointer == null ? null : List.of(DeviceVault.stack(state.getBlock(), pointer));
    }

    /**
     * From {@code playerWillDestroy}: a configured device also drops in creative mode, with the wrong tool and
     * with the game rule {@code doTileDrops} off, where the game would drop nothing at all.
     */
    public static void playerDestroys(Level level, BlockPos pos, BlockState state, Player player) {
        if (!(level instanceof ServerLevel server) || !player.isCreative() && player.hasCorrectToolForDrops(state)
                && server.getGameRules().getBoolean(GameRules.RULE_DOBLOCKDROPS)) {
            return;
        }
        var entity = level.getBlockEntity(pos);
        if (!(entity instanceof DeviceHolder)) return;
        var pointer = DeviceVault.get(server.getServer()).pointer(entity);
        if (pointer != null) spawn(level, pos, DeviceVault.stack(state.getBlock(), pointer));
    }

    /**
     * From the loader's block break event: false keeps the block, with a message, when the vault is full, and a
     * locker for anybody but its owner, operators and creative mode (machines which break with a player of their
     * own ask here and not for the mining speed).
     */
    public static boolean mayBreak(Player player, Level level, BlockPos pos) {
        // Before the rest: any block may hold up somebody's protected patch cable.
        if (CableGuard.stopsBreak(player, level, pos)) return false;
        if (!(level instanceof ServerLevel server) || !(level.getBlockEntity(pos) instanceof DeviceHolder)) {
            return true;
        }
        if (level.getBlockEntity(pos) instanceof LockerBlockEntity locker && !player.isCreative()
                && !locker.canManage(player)) {
            if (player instanceof ServerPlayer) {
                player.displayClientMessage(Component.translatable("gui.trunkline.locker.msg.denied"), true);
            }
            return false;
        }
        if (Protection.stops(player, level, pos)) return false;
        if (DeviceVault.get(server.getServer()).canKeep(server, pos)) return true;
        if (player instanceof ServerPlayer) {
            player.displayClientMessage(Component.translatable("gui.trunkline.device.vault_full"), true);
        }
        return false;
    }

    /**
     * From the block item's {@code onDestroyed}: the things inside fall out where the item was, unless that would
     * destroy them too (fire, lava); they then stay in the vault. A locker's things always stay there: whoever
     * carried its item off must not get them by destroying it.
     */
    public static void itemDestroyed(ItemEntity item) {
        var pointer = item.getItem().get(DevicePointer.TYPE);
        if (pointer == null || !(item.level() instanceof ServerLevel level) || item.isInLava() || item.isOnFire()
                || item.getItem().is(ModContent.LOCKER.asItem())) {
            return;
        }
        for (var stack : DeviceVault.get(level.getServer()).takeContents(pointer)) {
            spawn(level, item.blockPosition(), stack);
        }
    }

    /** Not {@code Block.popResource}, which a game rule turns off: these are the only copy. */
    private static void spawn(Level level, BlockPos pos, ItemStack stack) {
        var entity = new ItemEntity(level, pos.getX() + 0.5, pos.getY() + 0.25, pos.getZ() + 0.5, stack);
        entity.setDefaultPickUpDelay();
        level.addFreshEntity(entity);
    }

    /** A claimed network device must be a node before its settings can be put back, in either loader's order. */
    static void registerNode(ServerLevel level, BlockPos pos, UUID owner) {
        var service = NetworkService.current();
        if (service != null && level.getBlockState(pos).getBlock() instanceof NetworkBlock block) {
            service.blockPlaced(level, pos, block, owner);
        }
    }
}
