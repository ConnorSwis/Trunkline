package dev.trunkline.platform;

import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.level.block.state.BlockState;
import java.nio.file.Path;

/**
 * What shared code needs from the loader (docs/ARCHITECTURE.md). The loader's entry point
 * binds it before anything else; the loaders keep plain fields, so a call costs one interface call.
 */
public interface Platform {
    Path configDir();

    boolean isModLoaded(String id);

    CreativeModeTab.Builder creativeTab();

    /** A menu type whose opening data is the block's position. */
    <M extends AbstractContainerMenu> MenuType<M> blockMenu(BlockMenuFactory<M> factory);

    /** Opens a menu of a {@link #blockMenu} type for the player, sending {@code pos} with it. */
    void openBlockMenu(ServerPlayer player, MenuProvider menu, BlockPos pos);

    /** Whether the player's client can receive this payload. */
    boolean canSend(ServerPlayer player, CustomPacketPayload.Type<?> type);

    void send(ServerPlayer player, CustomPacketPayload payload);

    /**
     * Fires the loader's block break event for a player taking the block at {@code pos} by other means than
     * mining; false if a claim or protection mod (or a guard of ours on that event) refuses.
     */
    boolean mayBreak(ServerPlayer player, BlockPos pos);

    /**
     * Puts {@code state} at {@code pos} for a player who is not placing it by hand (the cable spool). The loader's
     * placement or use event is fired, so that claim and protection mods have their say; false, with the world
     * unchanged, if one refuses.
     */
    boolean place(ServerPlayer player, BlockPos pos, BlockState state);

    /**
     * Whether the block change under way undoes a placement which a protection or claim mod refused after the
     * block was there (NeoForge restores its snapshot; Fabric refuses before placing).
     */
    default boolean undoingPlacement(ServerLevel level) {
        return false;
    }

    static void bind(Platform platform) {
        if (PlatformBinding.bound != null) throw new IllegalStateException("Trunkline: the platform was bound twice");
        PlatformBinding.bound = platform;
    }

    static Platform get() {
        var platform = PlatformBinding.bound;
        if (platform == null) {
            throw new IllegalStateException("Trunkline: the platform is not bound; the loader's entry point must bind it first");
        }
        return platform;
    }
}

final class PlatformBinding {
    static volatile Platform bound;

    private PlatformBinding() {
    }
}
