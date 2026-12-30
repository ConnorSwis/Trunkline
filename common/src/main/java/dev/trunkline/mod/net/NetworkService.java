package dev.trunkline.mod.net;

import dev.trunkline.core.LuaValues;
import net.minecraft.server.level.ServerPlayer;
import dev.trunkline.mod.Faults;
import dev.trunkline.mod.gui.services.ServiceScreens;
import dev.trunkline.mod.gui.phone.PhoneScreens;
import dev.trunkline.mod.block.DeviceType;
import dan200.computercraft.api.lua.IComputerSystem;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.engine.Stats;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.graph.Wires;
import dev.trunkline.core.persist.Migrations;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.mod.TrunklineConfig;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.device.DeviceHolder;
import dev.trunkline.mod.device.DeviceVault;
import dev.trunkline.mod.block.Lights;
import dev.trunkline.mod.gui.screen.Screens;
import dev.trunkline.mod.persist.NetworkStats;
import dev.trunkline.mod.persist.EarlierSave;
import dev.trunkline.mod.persist.WorldStore;
import dev.trunkline.mod.phone.PhoneManager;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.rack.RackManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.LevelResource;

/**
 * The network of the running server: one engine, its persistence, the computers it can send events to, the
 * network interfaces attached to computers and the server racks. Block and world methods are for the server
 * thread; computer threads only reach the engine, {@link #nics()} and {@link #queueEvent}.
 */
public final class NetworkService {
    private static final int CHUNKS_PER_TICK = 256;

    private static volatile NetworkService current;

    private record ChunkRef(ServerLevel level, ChunkPos pos) {
    }

    private final MinecraftServer server;
    private final TrunklineConfig config;
    private final NetEngine engine;
    private final NicBindings nics;
    private final RackManager racks;
    private final WirelessBindings wireless;
    private final PhoneManager phones;
    private final Screens screens;
    private final dev.trunkline.mod.fax.FaxMachines faxes;
    private final dev.trunkline.mod.locker.LockerMachines lockers;
    private final StatusLights lights;
    private final Map<Integer, IComputerSystem> computers = new ConcurrentHashMap<>();
    private final LinkedHashSet<ChunkRef> loadedChunks = new LinkedHashSet<>();
    /** Nodes just created from a block whose saved settings may not have been loaded yet. */
    private final LinkedHashSet<NodePos> created = new LinkedHashSet<>();
    /** No stored network was found when this world started. */
    private final boolean fresh;
    private boolean warnedMissing;
    private final NetworkData data;
    private final GrantBudget<NodePos> grants = new GrantBudget<>();
    /** Changes of a router's records with a request id: a burst of 64, then 5 a second. */
    private final GrantBudget<NodePos> requests = new GrantBudget<>(64, 5);
    /** Line requests answered lately, which a program may ask for again however busy it has been. */
    private final LinkedHashSet<String> seenRequests = new LinkedHashSet<>();
    /** The NBT of the blocks of the last snapshots, by the engine's tree of each, which is new when a block changes. */
    private final Map<Tree, CompoundTag> savedNodes = new WeakHashMap<>();
    private final NetworkStats figures = new NetworkStats(this);

    /** Package visible so that tests can open stored data without replacing the running network. */
    NetworkService(MinecraftServer server, TrunklineConfig config, NetworkData data) {
        this.server = server;
        this.config = config;
        this.data = data;
        this.racks = new RackManager(server, config.racks);
        this.engine = data == null ? null : open(data);
        this.fresh = data != null && data.loaded() == null;
        if (engine != null) {
            var registry = engine.registry();
            engine.locked(() -> {
                registry.tlds.clear();
                registry.tlds.addAll(config.registry.tlds);
                registry.allowNewTlds = config.registry.allowNewTlds;
                registry.quotaPerOwner = config.registry.quotaPerOwner;
                registry.quotaPerComputer = config.registry.quotaPerComputer;
                registry.quotaPerPlayer = config.registry.quotaPerPlayer;
                registry.expiryTicks = config.registry.leaseDays * 24L * 3600 * 20;
                CarrierSetup.apply(server, engine, config);
                return null;
            });
            engine.homeFallback(config.web.homepage);
            data.attach(this);
        }
        this.nics = new NicBindings(this);
        this.wireless = new WirelessBindings(this);
        this.phones = new PhoneManager(this);
        this.screens = new Screens(this);
        this.faxes = new dev.trunkline.mod.fax.FaxMachines(this);
        this.lockers = new dev.trunkline.mod.locker.LockerMachines(this);
        this.lights = new StatusLights(this);
    }

    /** Keeps a copy of an unreadable file before the recovered network is saved over it. */
    private static boolean setAside(Path file) {
        if (!Files.exists(file)) return true;
        try {
            TrunklineMod.LOG.warn("Trunkline: the unreadable file is kept as {}", AtomicFiles.keepAside(file));
            return true;
        } catch (IOException e) {
            TrunklineMod.LOG.error("Trunkline: {} cannot be copied aside", file, e);
            return false;
        }
    }

    private NetEngine open(NetworkData data) {
        var stored = data.loaded();
        long seed = new SecureRandom().nextLong();
        if (stored == null) return new NetEngine(config.limits, seed, this::queueEvent);
        try {
            var tree = TreeNbt.read(stored.getCompound(NetworkData.NETWORK));
            // Not attached to the file, so it stays as it is.
            if (Migrations.earlier(tree)) {
                EarlierSave.found(WorldStore.get(server));
                return null;
            }
            var loaded = NetEngine.load(config.limits, seed, this::queueEvent, tree);
            // Both or neither: a damaged rack list turns networking off like any other damaged data.
            racks.load(stored.getCompound(NetworkData.RACKS));
            return loaded;
        } catch (RuntimeException e) {
            TrunklineMod.LOG.error("Trunkline: the network stored in data/{}.dat of this world cannot be used and has "
                    + "been left untouched. Networking is off.", NetworkData.NAME, e);
            return null;
        }
    }

    public static NetworkService current() {
        return current;
    }

    public static void start(MinecraftServer server, ServerLevel overworld, TrunklineConfig config) {
        var storage = overworld.getDataStorage();
        var data = storage.get(NetworkData.factory(), NetworkData.NAME);
        if (data == null) {
            var file = server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(NetworkData.NAME + ".dat");
            var backup = AtomicFiles.backup(file);
            var recovered = AtomicFiles.read(backup);
            if (recovered != null && setAside(file)) {
                TrunklineMod.LOG.warn("Trunkline: {} is missing or cannot be read; using the previous copy, {}. Changes "
                        + "made after that copy are lost.", file, backup);
                data = new NetworkData(recovered);
                data.fileReadable = false;
                storage.set(NetworkData.NAME, data);
            } else if (Files.exists(file)) {
                // Unreadable: registering new data here would overwrite it.
                TrunklineMod.LOG.error("Trunkline: {} cannot be read and has been left untouched, and there is no "
                        + "usable {}. Networking is off.", file, backup.getFileName());
            } else {
                data = storage.computeIfAbsent(NetworkData.factory(), NetworkData.NAME);
            }
        }
        WorldStore.get(server).configure(config.storage.reserveMB, config.storage.asyncSaves);
        Stats.shared().timings(config.stats.enabled);
        current = new NetworkService(server, config, data);
        if (current.engine != null) current.figures.register();
    }

    public static void stop(MinecraftServer server) {
        if (current != null && current.server == server) {
            current.figures.unregister();
            current = null;
        }
    }

    /**
     * For what was paid for (grants): puts the network's file on disk before the caller answers, so that a killed
     * server does not forget it. {@code applied}: something changed just now. Also true when an earlier one which
     * could not be written has been written now. Server thread.
     */
    public boolean keepGrant(boolean applied) {
        if (applied) data.owe();
        return data.writeOwed(server.getWorldPath(LevelResource.ROOT).resolve("data")
                .resolve(NetworkData.NAME + ".dat").normalize());
    }

    /** Refuses a new grant on this block when it has had too many written lately. Ask before applying one. */
    public void requireGrantRoom(NodePos block) {
        if (!grants.room(block, server.getTickCount())) {
            throw new NetException("rate_limited", "too many grants at once; nothing was changed, ask again with the same op");
        }
    }

    public void grantApplied(NodePos block) {
        grants.used(block, server.getTickCount());
    }

    /** As {@link #requireGrantRoom}, for a change with a request id; a request seen before is always answered. */
    public void requireRequestRoom(NodePos router, String request) {
        if (!seenRequests.contains(router + " " + request) && !requests.room(router, server.getTickCount())) {
            throw new NetException("rate_limited",
                    "too many requests at once; nothing was changed, ask again with the same requestId");
        }
    }

    public void requestApplied(NodePos router, String request) {
        requests.used(router, server.getTickCount());
        seenRequests.add(router + " " + request);
        if (seenRequests.size() > 1024) seenRequests.remove(seenRequests.iterator().next());
    }

    /** Something kept by the engine was changed directly, such as a computer's rights. */
    public void settingsChanged() {
        changed();
    }

    /** Sets or clears the provider a router works for; it must belong to the router's owner. Server thread only. */
    public void setProvider(NodePos router, Long asn) {
        if (asn != null) {
            var node = engine.node(router);
            var owner = node == null ? "" : node.attribute(DeviceSettings.OWNER);
            long number = asn;
            var provider = engine.locked(() -> engine.registry().providers().byAsn(number));
            if (provider == null || owner.isEmpty() || !provider.player().equals(owner)) {
                throw new NetException("denied", "that provider does not belong to the owner of this router");
            }
        }
        changeSettings(router, Collections.singletonMap(DeviceSettings.ASN, asn == null ? null : asn.toString()));
    }

    CompoundTag write(CompoundTag tag) {
        tag.put(NetworkData.NETWORK, TreeNbt.write(engine.save(), "nodes", savedNodes));
        tag.put(NetworkData.RACKS, racks.save());
        return tag;
    }

    public MinecraftServer server() {
        return server;
    }

    public TrunklineConfig config() {
        return config;
    }

    /** Null if the stored network could not be loaded. */
    public NetEngine engine() {
        return engine;
    }

    public NicBindings nics() {
        return nics;
    }

    public RackManager racks() {
        return racks;
    }

    public WirelessBindings wireless() {
        return wireless;
    }

    public PhoneManager phones() {
        return phones;
    }

    public dev.trunkline.mod.fax.FaxMachines faxes() {
        return faxes;
    }

    public dev.trunkline.mod.locker.LockerMachines lockers() {
        return lockers;
    }

    public StatusLights lights() {
        return lights;
    }

    public Screens screens() {
        return screens;
    }

    /** Opens whichever screen the device block at {@code pos} has; without permission it is read-only. */
    public void openDevice(ServerPlayer player, BlockPos pos) {
        if (!(player.serverLevel().getBlockEntity(pos) instanceof DeviceBlockEntity entity)) return;
        var services = ServiceScreens.of(this);
        if (entity.type() == DeviceType.PHONE) {
            screens.close(player);
            services.close(player);
            PhoneScreens.of(player.server).openDesk(player, pos);
        } else if (ServiceScreens.handles(entity.type())) {
            services.open(player, pos);
        } else {
            services.close(player);
            screens.open(player, pos);
        }
    }

    // ---- computers ----

    void computerStarted(int id, IComputerSystem computer) {
        computers.put(id, computer);
    }

    void computerStopped(int id, IComputerSystem computer) {
        computers.remove(id, computer);
    }

    /** The computers which are on. */
    public Map<Integer, IComputerSystem> computers() {
        return Collections.unmodifiableMap(computers);
    }

    boolean computerRunning(int id) {
        return computers.containsKey(id);
    }

    private void queueEvent(int hostId, String name, Object... args) {
        var computer = computers.get(hostId);
        if (computer != null) {
            figures.event(hostId);
            computer.queueEvent(name, LuaValues.freshAll(args));
        }
    }

    // ---- blocks ----

    /** A network block was placed, or its settings changed. */
    public void blockPlaced(ServerLevel level, BlockPos pos, NetworkBlock block, UUID owner) {
        if (engine == null) return;
        if (level.getBlockState(pos).hasProperty(Lights.PROPERTY)) lights.watch(Positions.node(level, pos));
        var node = block.nodeSpec(Positions.node(level, pos), owner);
        if (node == null) return;
        var entity = level.getBlockEntity(pos) instanceof DeviceBlockEntity device ? device : null;
        // A copied block must not take another device's id with it.
        if (entity != null && entity.deviceId() != null) DeviceVault.get(server).adopt(level, pos);
        // Settings win in this order: what the network already holds, then the block's copy, then the defaults.
        var attributes = new HashMap<>(node.attributes());
        if (entity != null) attributes.putAll(entity.settings());
        var stored = engine.node(node.pos());
        if (stored != null && stored.kind() == node.kind()) {
            // A block is registered once before its placer is known. That default gives way to the owner's.
            var ownerless = owner != null && stored.attribute(DeviceSettings.OWNER).isEmpty()
                    ? block.nodeSpec(node.pos(), null).attributes() : Map.<String, String>of();
            var saved = entity == null ? Map.<String, String>of() : entity.settings();
            stored.attributes().forEach((key, value) -> {
                if (value.equals(ownerless.get(key)) && !saved.containsKey(key)) return;
                // A new owner replaces the stored one; a registration without one keeps it. NeoForge needs that:
                // placing from an item there calls setPlacedBy before onPlace, the other way round from Fabric.
                if (owner == null || !key.equals(DeviceSettings.OWNER)) attributes.put(key, value);
            });
        }
        block.fromState(level.getBlockState(pos), attributes);
        block.fromWorld(level, pos, level.getBlockState(pos), attributes);
        int faces = node.kind() == NodeKind.CABLE ? node.faceMask()
                : block.faces(level.getBlockState(pos), node.faceMask());
        engine.put(new NodeSpec(node.pos(), node.kind(), node.medium(), faces, attributes));
        if (stored == null && entity != null) created.add(node.pos());
        if (entity != null && owner != null) DeviceVault.get(server).ensure(level, pos);
        if (node.kind() == NodeKind.PHONE) telephonePresent(block, node.pos());
        if (node.kind() == NodeKind.LOCKER) lockers.blockPresent(node.pos());
        changed();
    }

    /** Whether this is the item an address credit costs. */
    public boolean isCreditItem(ItemStack stack) {
        return engine != null && !stack.isEmpty()
                && BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals(config.registry.creditItem);
    }

    /** A player pays one item on a registry node for one address credit of their own. Server thread only. */
    public void buyCredit(ServerPlayer player, ItemStack stack, BlockPos pos) {
        var node = Positions.node(player.level(), pos);
        if (engine == null || engine.node(node) == null) return;
        var me = player.getUUID().toString();
        try {
            int now = engine.locked(() -> {
                engine.registry().providers().addCredit(me, 1);
                return engine.registry().providers().credits(me);
            });
            stack.consume(1, player);
            changed();
            player.displayClientMessage(Component.translatable("block.trunkline.registry_node.credit", now)
                    .withStyle(ChatFormatting.GREEN), true);
        } catch (NetException e) {
            player.displayClientMessage(Component.literal(e.getMessage()).withStyle(ChatFormatting.RED), true);
        }
    }

    /** The stored network is out of date. */
    private void changed() {
        if (data != null && engine != null) data.setDirty();
    }

    private void telephonePresent(Object block, NodePos pos) {
        if (block instanceof dev.trunkline.mod.fax.FaxBlock) faxes.blockPresent(pos);
        else phones.blockPresent(pos);
    }

    /**
     * A copied block (/clone, a structure) is placed first and given its saved settings afterwards, so a node
     * which was just created takes them over one tick later.
     */
    private void applyCopiedSettings() {
        for (var each = created.iterator(); each.hasNext();) {
            var pos = each.next();
            // Off the list first: a device which cannot take its settings is not tried again every tick.
            each.remove();
            Faults.run("settings of the device at " + pos, () -> applyCopiedSettings(pos));
        }
    }

    private void applyCopiedSettings(NodePos pos) {
        var level = server.getLevel(Positions.dimension(pos));
        var stored = engine.node(pos);
        if (level == null || stored == null || !level.isLoaded(Positions.block(pos))
                || !(level.getBlockEntity(Positions.block(pos)) instanceof DeviceBlockEntity device)) {
            return;
        }
        // A copy of another device stays blank; a moved one has its settings back already.
        if (device.deviceId() != null && DeviceVault.get(server).adopt(level, Positions.block(pos))) return;
        var attributes = new HashMap<>(stored.attributes());
        attributes.putAll(device.settings());
        if (device.owner() != null) attributes.put(DeviceSettings.OWNER, device.owner().toString());
        if (device.getBlockState().getBlock() instanceof NetworkBlock block) {
            block.fromState(device.getBlockState(), attributes);
        }
        engine.put(new NodeSpec(pos, stored.kind(), stored.medium(), stored.faceMask(), attributes));
    }

    /**
     * Changes settings of a device; a null value removes one. The caller has checked who is asking. Server
     * thread only.
     */
    public void changeSettings(NodePos pos, Map<String, String> changes) {
        var stored = engine == null ? null : engine.node(pos);
        if (stored == null) throw new NetException("not_found", "the device is not part of the network");
        var attributes = new HashMap<>(stored.attributes());
        changes.forEach((key, value) -> {
            if (value == null) attributes.remove(key);
            else attributes.put(key, value);
        });
        engine.put(new NodeSpec(pos, stored.kind(), stored.medium(), stored.faceMask(), attributes));
        changed();
        var level = server.getLevel(Positions.dimension(pos));
        if (level != null && level.isLoaded(Positions.block(pos))
                && level.getBlockEntity(Positions.block(pos)) instanceof DeviceBlockEntity device) {
            var copy = new HashMap<>(attributes);
            copy.remove(DeviceSettings.OWNER);
            device.setSettings(copy);
        }
    }

    /** A network block was really removed (broken or replaced), not merely unloaded. */
    public void blockRemoved(ServerLevel level, BlockPos pos) {
        // Kept before anything here forgets it; a second call for the same removal does nothing.
        if (level.getBlockEntity(pos) instanceof DeviceHolder) DeviceVault.get(server).park(level, pos);
        var node = Positions.node(level, pos);
        racks.remove(node);
        lights.forget(node);
        if (engine == null) return;
        nics.removed(node);
        phones.blockRemoved(node);
        faxes.blockRemoved(node);
        lockers.blockRemoved(node);
        engine.remove(node);
        changed();
    }

    // ---- chunks ----

    public void chunkLoaded(ServerLevel level, ChunkPos pos) {
        if (engine != null) loadedChunks.add(new ChunkRef(level, pos));
    }

    /**
     * Makes the graph agree with the blocks of a loaded chunk, which may have been changed without us knowing
     * (world editors, crashes, a graph saved at another moment). Does nothing if the chunk is not loaded.
     */
    public void reconcile(ServerLevel level, ChunkPos chunkPos) {
        if (engine == null) return;
        LevelChunk chunk = level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z);
        if (chunk == null) return;
        var dim = level.dimension().location().toString();
        for (NodeSpec node : engine.nodesInChunk(dim, chunkPos.x, chunkPos.z)) {
            var state = chunk.getBlockState(Positions.block(node.pos()));
            if (state.getBlock() instanceof NetworkBlock block && block.matches(node)) continue;
            nics.removed(node.pos());
            if (node.kind() == NodeKind.PHONE) faxes.leftBehind(node.pos(), false);
            engine.remove(node.pos());
        }
        var sections = chunk.getSections();
        for (int index = 0; index < sections.length; index++) {
            var section = sections[index];
            if (!section.maybeHas(state -> state.getBlock() instanceof NetworkBlock)) continue;
            int baseY = chunk.getSectionYFromSectionIndex(index) << 4;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        if (!(section.getBlockState(x, y, z).getBlock() instanceof NetworkBlock block)) continue;
                        var pos = new BlockPos(chunkPos.getMinBlockX() + x, baseY + y, chunkPos.getMinBlockZ() + z);
                        var node = Positions.node(level, pos);
                        if (section.getBlockState(x, y, z).hasProperty(Lights.PROPERTY)) lights.watch(node);
                        var known = engine.node(node);
                        // Saved at different moments, the network may remember a cable other than the block is.
                        if (known != null && known.kind() == NodeKind.CABLE) {
                            var state = section.getBlockState(x, y, z);
                            var now = new HashMap<>(known.attributes());
                            block.fromState(state, now);
                            block.fromWorld(level, pos, state, now);
                            if (!now.equals(known.attributes())) blockPlaced(level, pos, block, null);
                        }
                        if (known != null) {
                            // A telephone must be running to be rung.
                            if (known.kind() == NodeKind.PHONE) telephonePresent(block, node);
                            if (known.kind() == NodeKind.LOCKER) lockers.blockPresent(node);
                            // Broken according to the vault, yet standing: saved at different moments.
                            var parked = DeviceVault.get(server).recovery(level, pos);
                            if (parked != null) {
                                parked.run();
                                DeviceVault.get(server).adopt(level, pos);
                            }
                            // Nodes placed before ids were given at placement.
                            if (chunk.getBlockEntity(pos) instanceof DeviceBlockEntity device
                                    && device.owner() != null) {
                                DeviceVault.get(server).ensure(level, pos);
                            }
                            continue;
                        }
                        if (fresh && !warnedMissing) {
                            warnedMissing = true;
                            TrunklineMod.LOG.warn("Trunkline: this world has network blocks (first at {}) but no "
                                    + "data/{}.dat was found. The network is being rebuilt from the blocks; domain names, "
                                    + "leases, router settings and passwords are not recovered.", node, NetworkData.NAME);
                        }
                        var owner = chunk.getBlockEntity(pos) instanceof DeviceBlockEntity device ? device.owner() : null;
                        var lost = DeviceVault.get(server).recovery(level, pos);
                        blockPlaced(level, pos, block, owner);
                        if (lost != null) lost.run();
                    }
                }
            }
        }
        racks.reconcile(level, chunk);
    }

    // ---- tick ----

    public void tick() {
        if (engine == null) return;
        long start = System.nanoTime();
        // Each part on its own, so that one bad device does not stop the others.
        Faults.run("chunk check", () -> {
            var chunks = loadedChunks.iterator();
            for (int budget = CHUNKS_PER_TICK; budget > 0 && chunks.hasNext(); budget--) {
                var ref = chunks.next();
                chunks.remove();
                reconcile(ref.level(), ref.pos());
            }
        });
        applyCopiedSettings();
        Faults.run("engine", () -> engine.tick(server.getTickCount()));
        Faults.run("racks", () -> racks.tick(server.getTickCount()));
        Faults.run("telephones", () -> phones.tick(server.getTickCount()));
        Faults.run("fax machines", faxes::tick);
        Faults.run("lockers", lockers::tick);
        Faults.run("screens", screens::tick);
        Faults.run("device events", () -> dev.trunkline.mod.peripheral.DeviceWatch.tick(this));
        Faults.run("status lights", () -> lights.tick(server.getTickCount()));
        if (server.getTickCount() % 20 == 0) Faults.run("interfaces", nics::retry);
        changed();
        figures.tick(server.getTickCount(), System.nanoTime() - start);
    }
}
