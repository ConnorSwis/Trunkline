package dev.trunkline.mod;

import com.mojang.brigadier.CommandDispatcher;
import dan200.computercraft.api.ComputerCraftAPI;
import dev.trunkline.mod.cell.CellMod;
import dev.trunkline.mod.cell.SimCardItem;
import dev.trunkline.mod.cell.SimDriveApi;
import dev.trunkline.mod.cell.Sims;
import dev.trunkline.mod.cell.web.WebApps;
import dev.trunkline.mod.fax.FaxData;
import dev.trunkline.mod.fax.FaxScreens;
import dev.trunkline.mod.gui.phone.PhonePackets;
import dev.trunkline.mod.gui.phone.PhoneScreens;
import dev.trunkline.mod.gui.screen.ScreenPackets;
import dev.trunkline.mod.gui.services.ServicePackets;
import dev.trunkline.mod.identity.SignedCheck;
import dev.trunkline.mod.net.ComputerApis;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.persist.EarlierSave;
import dev.trunkline.mod.persist.WorldStore;
import dev.trunkline.mod.voice.VoiceMod;
import dev.trunkline.platform.Platform;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

/**
 * What the loaders call. Each loader subscribes to its own events once, filters them as said on the method, and
 * calls these; it does nothing else.
 *
 * <p>Order: within one method, the parts run in the order in which the Fabric callbacks were registered before
 * the port (the parts of TrunklineMod first, then the voice layer). {@code LifecycleOrderTest} holds it to this:
 * <pre>
 * setup               config load; CC API factories: ComputerApis::session BEFORE ComputerApis::global
 * serverStarted       PhoneScreens
 * overworldLoaded     WorldStore.start, NetworkService.start
 * chunkLoaded         NetworkService
 * serverTick          ServicePackets, PhoneScreens, FaxScreens, NetworkService, CellMod, VoiceMod, EarlierSave,
 *                     WorldStore
 * playerLeft          ScreenPackets, ServicePackets, PhonePackets, VoiceMod
 * playerDied          VoiceMod
 * playerChangedWorld  VoiceMod
 * serverStopped       PhoneScreens, FaxScreens, CellMod, NetworkService.stop, VoiceMod, Sims, WebApps,
 *                     SignedCheck, WorldStore (flush)
 * commands            TrunklineCommands
 * </pre>
 * Faults: a fault in the tick of one part is logged and does not stop the parts after it (see {@link Faults}; the
 * phone screens and the cellphones catch their own).
 */
public final class Lifecycle {
    private static TrunklineConfig config;

    private Lifecycle() {
    }

    /** Once, on both sides, after the platform is bound and before any server exists. */
    public static void setup() {
        config = TrunklineConfig.load(Platform.get().configDir().resolve("trunkline.json"));
        // Order matters: the session API must start before the Lua global does, or its first events are lost.
        ComputerCraftAPI.registerAPIFactory(ComputerApis::session);
        ComputerCraftAPI.registerAPIFactory(ComputerApis::global);
        ComputerCraftAPI.registerAPIFactory(SimDriveApi::new);
        // A disk drive takes the SIM card, so that it can be written.
        ComputerCraftAPI.registerMediaProvider(stack -> stack.getItem() instanceof SimCardItem ? SimCardItem.MEDIA : null);
    }

    /** A server, dedicated or integrated, is about to run its first tick. */
    public static void serverStarted(MinecraftServer server) {
        PhoneScreens.serverStarted(server);
    }

    /** The server's overworld, only; it loads before spawn chunks and before any computer exists. */
    public static void overworldLoaded(MinecraftServer server, ServerLevel level) {
        WorldStore.start(server);
        // Read again for each world: what was changed in the settings screen since the game started counts.
        config = TrunklineConfig.load(Platform.get().configDir().resolve("trunkline.json"));
        NetworkService.start(server, level, config);
    }

    /** Server chunks only. The chunk may not be fully loaded yet: only its position is noted. */
    public static void chunkLoaded(ServerLevel level, ChunkPos pos) {
        var service = NetworkService.current();
        if (service != null) service.chunkLoaded(level, pos);
    }

    /** Once, at the end of every server tick. */
    public static void serverTick(MinecraftServer server) {
        Faults.run("service screens", () -> ServicePackets.serverTick(server));
        PhoneScreens.serverTick(server);
        Faults.run("fax screens", () -> FaxScreens.serverTick(server));
        networkTick(server);
        CellMod.serverTick();
        Faults.run("voice", () -> VoiceMod.serverTick(server));
        Faults.run("earlier save", () -> EarlierSave.serverTick(server));
        WorldStore.serverTick(server);
    }

    private static void networkTick(MinecraftServer server) {
        var service = NetworkService.current();
        if (service == null || service.server() != server) return;
        try {
            service.tick();
        } catch (RuntimeException e) {
            // A fault of the network must never stop the server.
            TrunklineMod.LOG.error("The network tick failed", e);
        }
    }

    /** A player is leaving the server; the player object is still whole. */
    public static void playerLeft(ServerPlayer player) {
        ScreenPackets.playerLeft(player);
        ServicePackets.playerLeft(player);
        PhonePackets.playerLeft(player);
        VoiceMod.playerLost(player);
    }

    public static void playerDied(ServerPlayer player) {
        VoiceMod.playerLost(player);
    }

    /** The player is now in another dimension. */
    public static void playerChangedWorld(ServerPlayer player) {
        VoiceMod.playerChangedWorld(player);
    }

    /**
     * After the server has saved and closed. Releases everything held for it, so that the next integrated server
     * of the same game starts clean.
     */
    public static void serverStopped(MinecraftServer server) {
        PhoneScreens.serverStopped(server);
        FaxScreens.serverStopped(server);
        dev.trunkline.mod.locker.LockerScreens.serverStopped();
        CellMod.serverStopped(server);
        NetworkService.stop(server);
        VoiceMod.serverStopped(server);
        Sims.stop(server);
        WebApps.stop(server);
        SignedCheck.stop(server);
        // Last: what the parts above still hold is written and the writer is joined.
        WorldStore.stop(server);
        FaxData.stop(server);
    }

    public static void commands(CommandDispatcher<CommandSourceStack> dispatcher) {
        TrunklineCommands.register(dispatcher);
    }
}
