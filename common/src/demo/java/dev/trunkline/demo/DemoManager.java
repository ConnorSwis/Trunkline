package dev.trunkline.demo;

import dan200.computercraft.api.ComputerCraftAPI;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.host.InterfaceInfo;
import dev.trunkline.core.service.AccessRules;
import dev.trunkline.core.router.PortConfig;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/**
 * The demonstration: a small Internet of real blocks and real computers. This class only places blocks, gives
 * the routers their settings and tells each computer its role through {@code trunkline.provision()}; everything
 * the computers then do is done by ROM scripts (rom/modules/main/trunkline/demo.lua) which write ordinary files.
 * Server thread only.
 */
public final class DemoManager {
    /** The two networks belong to two different owners, neither of them a player. */
    private static final UUID NORTH_OWNER = UUID.nameUUIDFromBytes("trunkline-demo:north".getBytes(StandardCharsets.UTF_8));
    private static final UUID SOUTH_OWNER = UUID.nameUUIDFromBytes("trunkline-demo:south".getBytes(StandardCharsets.UTF_8));
    private static final int LAN_PORT = Direction.EAST.ordinal();
    private static final Pattern PUBLIC_KEY = Pattern.compile("public\\s*=\\s*\"([0-9a-f]{64})\"");
    private static final long DISK = 1_000_000;

    /** Why the demonstration was not built or removed; the message is for the person who asked. */
    public static final class DemoException extends RuntimeException {
        DemoException(String message) {
            super(message);
        }
    }

    private record Step(BlockPos pos, BlockState state) {
    }

    private final NetworkService service;
    private final MinecraftServer server;
    private final DemoData data;
    private final SecureRandom random = new SecureRandom();

    public DemoManager(NetworkService service) {
        this.service = service;
        this.server = service.server();
        this.data = DemoData.of(server);
    }

    public boolean built() {
        return data.built();
    }

    public String northDomain() {
        return data.north;
    }

    public String southDomain() {
        return data.south;
    }

    public Map<String, Integer> computers() {
        return Map.copyOf(data.computers);
    }

    public Map<String, String> passwords() {
        return Map.copyOf(data.passwords);
    }

    /** Where a station, "router-north" or "router-south" stands. */
    public BlockPos position(String name) {
        var origin = data.origin;
        return switch (name) {
            case "router-north" -> origin.offset(0, 0, DemoLayout.NORTH_Z);
            case "router-south" -> origin.offset(0, 0, DemoLayout.SOUTH_Z);
            case "access-point" -> origin.offset(DemoLayout.ACCESS_POINT_X, 1, DemoLayout.NORTH_Z);
            case "tower" -> origin.offset(DemoLayout.TOWER_X, 1, DemoLayout.NORTH_Z);
            case "supplies" -> supplies(origin);
            case "backbone" -> origin.offset(0, 0, DemoLayout.BACKBONE_Z);
            case "diag" -> origin.offset(0, 1, DemoLayout.SOUTH_Z);
            default -> DemoLayout.STATIONS.stream().filter(s -> s.name().equals(name)).findFirst()
                    .map(s -> origin.offset(s.x(), 1, s.z())).orElseThrow(() -> new DemoException("no station " + name));
        };
    }

    // ---- build ----

    public void build(ServerLevel level, BlockPos origin) {
        if (data.built()) {
            throw new DemoException("a demonstration already stands at " + data.origin.toShortString() + " in "
                    + data.dimension + "; run /trunkline demo remove first");
        }
        if (origin.getY() < level.getMinBuildHeight() || origin.getY() + DemoLayout.HEIGHT > level.getMaxBuildHeight()) {
            throw new DemoException("that height is outside the world");
        }
        var steps = plan(origin);
        loadChunks(level, origin);
        check(level, steps);

        var engine = service.engine();
        var registry = engine.registry();
        var tld = engine.locked(() -> registry.tlds.getFirst());
        String north = null, south = null;
        for (int n = 1; n < 100 && north == null; n++) {
            var suffix = n == 1 ? "" : Integer.toString(n);
            var names = java.util.stream.Stream.of("north", "south")
                    .map(name -> name + suffix + "." + tld).toList();
            if (engine.locked(() -> names.stream().allMatch(name -> registry.owner(name) == null))) {
                north = names.get(0);
                south = names.get(1);
            }
        }
        if (north == null) throw new DemoException("no free demonstration domain names in ." + tld);

        data.dimension = level.dimension().location().toString();
        data.origin = origin.immutable();
        data.north = north;
        data.south = south;
        data.town = "";
        for (var name : List.of("router-north", "router-south", "guest")) {
            data.passwords.put(name, password());
        }
        data.setDirty();
        try {
            populate(level, origin, steps);
        } catch (RuntimeException e) {
            remove();
            throw e;
        }
    }

    /** The network blocks and sign posts, in an order in which each has what it stands on. */
    private static List<Step> plan(BlockPos origin) {
        var steps = new ArrayList<Step>();
        for (int z : new int[] { DemoLayout.NORTH_Z, DemoLayout.SOUTH_Z }) {
            steps.add(new Step(origin.offset(0, 0, z), ModContent.ROUTER.defaultBlockState()));
        }
        for (int z = DemoLayout.NORTH_Z + 1; z < DemoLayout.SOUTH_Z; z++) {
            steps.add(new Step(origin.offset(0, 0, z), ModContent.FIBER_CABLE.defaultBlockState()));
        }
        for (int x = 1; x <= DemoLayout.NORTH_END; x++) {
            steps.add(new Step(origin.offset(x, 0, DemoLayout.NORTH_Z), ModContent.COPPER_CABLE.defaultBlockState()));
            if (x <= DemoLayout.SOUTH_END) {
                steps.add(new Step(origin.offset(x, 0, DemoLayout.SOUTH_Z), ModContent.COPPER_CABLE.defaultBlockState()));
            }
        }
        for (var station : DemoLayout.STATIONS) {
            steps.add(new Step(origin.offset(station.x(), 0, station.z()), ModContent.NETWORK_INTERFACE.defaultBlockState()));
        }
        // The diagnostics computer's interface sits on top of the cable beside the south router.
        steps.add(new Step(origin.offset(1, 1, DemoLayout.SOUTH_Z), ModContent.NETWORK_INTERFACE.defaultBlockState()));
        steps.add(new Step(origin.offset(DemoLayout.REGISTRY_X, 0, DemoLayout.NORTH_Z - 1),
                ModContent.REGISTRY_NODE.defaultBlockState()));
        steps.add(new Step(origin.offset(DemoLayout.ACCESS_POINT_X, 1, DemoLayout.NORTH_Z),
                ModContent.ACCESS_POINT.defaultBlockState()));
        steps.add(new Step(origin.offset(DemoLayout.TOWER_X, 1, DemoLayout.NORTH_Z),
                ModContent.RADIO_TOWER.defaultBlockState()));
        for (var rack : racks(origin)) steps.add(new Step(rack, ModContent.SERVER_RACK.defaultBlockState()));
        return steps;
    }

    /**
     * One server rack in every chunk which holds a server computer, beside the first of them, so that the
     * services run while nobody is near.
     */
    static List<BlockPos> racks(BlockPos origin) {
        var out = new LinkedHashMap<ChunkPos, BlockPos>();
        for (var station : DemoLayout.STATIONS) {
            if (station.host() == 0) continue; // a player's computer, not a server
            var computer = origin.offset(station.x(), 1, station.z());
            var chunk = new ChunkPos(computer);
            var beside = computer.offset(1, -1, 0);
            if (!new ChunkPos(beside).equals(chunk)) beside = computer.offset(-1, -1, 0);
            out.putIfAbsent(chunk, beside);
        }
        return List.copyOf(out.values());
    }

    private static BlockPos supplies(BlockPos origin) {
        return origin.offset(DemoLayout.SUPPLIES_X, 0, DemoLayout.NORTH_Z - 1);
    }

    private static List<BlockPos> posts(BlockPos origin) {
        return List.of(
                origin.offset(DemoLayout.GUIDE_X[0], 0, DemoLayout.NORTH_Z - 1),
                origin.offset(DemoLayout.GUIDE_X[1], 0, DemoLayout.NORTH_Z - 1),
                origin.offset(-1, 0, DemoLayout.NORTH_Z), origin.offset(-1, 0, DemoLayout.SOUTH_Z),
                origin.offset(1, 0, DemoLayout.BACKBONE_Z));
    }

    private record Sign(BlockPos pos, List<String> lines) {
    }

    private List<Sign> signs(BlockPos origin) {
        var out = new ArrayList<Sign>();
        for (var station : DemoLayout.STATIONS) {
            out.add(new Sign(origin.offset(station.x(), 2, station.z()), station.sign()));
        }
        out.add(new Sign(origin.offset(0, 2, DemoLayout.SOUTH_Z), DemoLayout.DIAG.sign()));
        out.add(new Sign(origin.offset(-1, 1, DemoLayout.NORTH_Z), List.of("Router NORTH", "its own owner",
                "password:", data.passwords.getOrDefault("router-north", ""))));
        out.add(new Sign(origin.offset(-1, 1, DemoLayout.SOUTH_Z), List.of("Router SOUTH", "its own owner",
                "password:", data.passwords.getOrDefault("router-south", ""))));
        out.add(new Sign(origin.offset(1, 1, DemoLayout.BACKBONE_Z), List.of("Backbone fibre", "between the two",
                "networks. Break", "it and repair it")));
        out.add(new Sign(origin.offset(DemoLayout.REGISTRY_X, 1, DemoLayout.NORTH_Z - 1),
                List.of("Registry node", "who owns which", "domain name", "10.255.0.53")));
        out.add(new Sign(origin.offset(DemoLayout.GUIDE_X[0], 1, DemoLayout.NORTH_Z - 1),
                List.of("CELLPHONES", "take one from", "the chest and", "use it")));
        out.add(new Sign(origin.offset(DemoLayout.GUIDE_X[1], 1, DemoLayout.NORTH_Z - 1),
                List.of("1 join the", "Wi-Fi", "2 browse to", "%south%")));
        return out;
    }

    private static List<BlockPos> computerPositions(BlockPos origin) {
        var out = new ArrayList<BlockPos>();
        for (var station : DemoLayout.STATIONS) out.add(origin.offset(station.x(), 1, station.z()));
        out.add(origin.offset(0, 1, DemoLayout.SOUTH_Z));
        return out;
    }

    private static void loadChunks(ServerLevel level, BlockPos origin) {
        var from = new ChunkPos(origin.offset(DemoLayout.MIN_X - 1, 0, DemoLayout.MIN_Z - 1));
        var to = new ChunkPos(origin.offset(DemoLayout.MAX_X + 1, 0, DemoLayout.MAX_Z + 1));
        for (int x = from.x; x <= to.x; x++) {
            for (int z = from.z; z <= to.z; z++) level.getChunk(x, z);
        }
    }

    /** Nothing is placed unless every place is free and nothing of the demonstration would join other wiring. */
    private void check(ServerLevel level, List<Step> steps) {
        var origin = steps.getFirst().pos().offset(0, 0, -DemoLayout.NORTH_Z);
        var wanted = new ArrayList<BlockPos>();
        steps.forEach(step -> wanted.add(step.pos()));
        wanted.addAll(posts(origin));
        signs(origin).forEach(sign -> wanted.add(sign.pos()));
        wanted.addAll(computerPositions(origin));
        wanted.add(supplies(origin));
        for (var pos : wanted) {
            var state = level.getBlockState(pos);
            if (!state.canBeReplaced()) {
                throw new DemoException("cannot build here: " + state.getBlock().getName().getString() + " at "
                        + pos.toShortString() + " is in the way");
            }
        }
        for (var step : steps) {
            for (var direction : Direction.values()) {
                var neighbour = step.pos().relative(direction);
                if (level.getBlockState(neighbour).getBlock() instanceof NetworkBlock && !wanted.contains(neighbour)) {
                    throw new DemoException("cannot build here: network wiring at " + neighbour.toShortString()
                            + " would be joined to the demonstration");
                }
            }
        }
    }

    private void populate(ServerLevel level, BlockPos origin, List<Step> steps) {
        var engine = service.engine();
        for (var step : steps) {
            var owner = step.pos().getZ() - origin.getZ() < DemoLayout.BACKBONE_Z ? NORTH_OWNER : SOUTH_OWNER;
            place(level, step.pos(), step.state());
            if (level.getBlockEntity(step.pos()) instanceof DeviceBlockEntity device) {
                device.setOwner(owner);
                service.blockPlaced(level, step.pos(), (NetworkBlock) step.state().getBlock(), owner);
            }
        }

        // A chunk with a rack serves a limited number of interfaces; the demonstration may need all of its own.
        for (var rack : racks(origin)) {
            service.racks().allowInterfaces(Positions.node(level, rack), DemoLayout.STATIONS.size() + 2);
        }

        // The demonstration's routers route between each other, which home routers do not: they are plain ones.
        for (var name : List.of("router-north", "router-south")) {
            var changes = new java.util.HashMap<String, String>();
            changes.put(DeviceSettings.ROLE, null);
            changes.put(DeviceSettings.TIER, null);
            changes.put(DeviceSettings.WAN, null);
            service.changeSettings(Positions.node(level, position(name)), changes);
        }

        // The routers have allocated a subnet for every linked port; fixed hosts and DHCP share the LAN's.
        var lans = new LinkedHashMap<Boolean, Cidr>();
        for (boolean north : new boolean[] { true, false }) {
            var name = north ? "router-north" : "router-south";
            var pos = Positions.node(level, position(name));
            var router = engine.router(pos);
            var config = router.ports().get(LAN_PORT).config();
            if (config.address() == null) throw new DemoException("the " + name + " got no subnet; is the pool full?");
            var lan = config.address();
            lans.put(north, lan);
            router.setPort(LAN_PORT, new PortConfig(lan, true, true, address(lan, 100), address(lan, 199),
                    List.of(address(lan, 2)), true));
            engine.setDevicePassword(pos, data.passwords.get(name).getBytes(StandardCharsets.UTF_8));
        }

        var stations = new ArrayList<>(DemoLayout.STATIONS);
        stations.add(DemoLayout.DIAG);
        for (var station : stations) {
            int id = ComputerCraftAPI.createUniqueNumberedSaveDir(server, "computer");
            data.computers.put(station.name(), id);
        }
        data.setDirty();
        for (var station : stations) {
            int id = data.computers.get(station.name());
            engine.setProvision(id, "demo." + station.role(), config(station, lans));
            computer(level, position(station.name()), id, station.name());
        }

        for (var base : List.of("access-point", "tower")) {
            var name = base.equals("tower") ? Map.entry(DeviceSettings.CHANNEL, DemoLayout.CHANNEL)
                    : Map.entry(DeviceSettings.SSID, DemoLayout.WIFI);
            service.changeSettings(Positions.node(level, position(base)),
                    Map.of(name.getKey(), name.getValue()));
        }
        supplies(level, supplies(origin));

        for (var post : posts(origin)) place(level, post, Blocks.SMOOTH_STONE.defaultBlockState());
        for (var sign : signs(origin)) sign(level, sign);
    }

    private static Ip4 address(Cidr lan, int host) {
        return new Ip4(lan.network().value() + host);
    }

    /** What a computer is told about itself and its neighbours. */
    private Map<String, Object> config(DemoLayout.Station station, Map<Boolean, Cidr> lans) {
        var lan = lans.get(station.north());
        var out = new LinkedHashMap<String, Object>();
        out.put("name", station.name());
        out.put("north", data.north);
        out.put("south", data.south);
        out.put("domain", station.north() ? data.north : data.south);
        if (station.host() != 0) {
            out.put("address", address(lan, station.host()) + "/24");
            out.put("gateway", lan.address().toString());
            // The name server asks itself nothing at start: it registers at the registry's fixed address.
            out.put("dns", address(lan, 2).toString());
        }
        var northHosts = new LinkedHashMap<String, Object>();
        var southHosts = new LinkedHashMap<String, Object>();
        for (var other : DemoLayout.STATIONS) {
            if (other.host() == 0) continue;
            (other.north() ? northHosts : southHosts).put(other.role(), address(lans.get(other.north()), other.host()).toString());
        }
        out.put("northHosts", northHosts);
        out.put("southHosts", southHosts);
        return out;
    }

    private String password() {
        var letters = "abcdefghjkmnpqrstuvwxyz23456789";
        var out = new StringBuilder();
        for (int i = 0; i < 8; i++) out.append(letters.charAt(random.nextInt(letters.length())));
        return out.toString();
    }

    private void place(ServerLevel level, BlockPos pos, BlockState state) {
        if (!level.setBlock(pos, state, Block.UPDATE_ALL)) {
            throw new DemoException("the block at " + pos.toShortString() + " could not be placed");
        }
        data.blocks.add(new DemoData.Placed(pos.immutable(), BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString()));
        data.setDirty();
    }

    private void computer(ServerLevel level, BlockPos pos, int id, String label) {
        var block = BuiltInRegistries.BLOCK.get(ResourceLocation.parse("computercraft:computer_advanced"));
        var state = block.defaultBlockState();
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            state = state.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
        }
        place(level, pos, state);
        var entity = level.getBlockEntity(pos);
        if (entity == null) throw new DemoException("no computer at " + pos.toShortString());
        // CC: Tweaked's own save tags; there is no public API for placing a computer.
        var tag = new CompoundTag();
        tag.putInt("ComputerId", id);
        tag.putString("Label", label);
        tag.putBoolean("On", true);
        entity.loadWithComponents(tag, level.registryAccess());
        entity.setChanged();
    }

    /** The chest a visitor takes a cellphone from. */
    private void supplies(ServerLevel level, BlockPos pos) {
        place(level, pos, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH));
        if (!(level.getBlockEntity(pos) instanceof Container chest)) {
            throw new DemoException("no chest at " + pos.toShortString());
        }
        for (int i = 0; i < DemoLayout.CELLPHONES; i++) chest.setItem(10 + 2 * i, new ItemStack(ModContent.CELLPHONE));
        chest.setChanged();
    }

    private void sign(ServerLevel level, Sign sign) {
        place(level, sign.pos(), Blocks.OAK_SIGN.defaultBlockState().setValue(StandingSignBlock.ROTATION, 8));
        if (!(level.getBlockEntity(sign.pos()) instanceof SignBlockEntity entity)) return;
        var text = new SignText();
        for (int i = 0; i < sign.lines().size(); i++) {
            var line = sign.lines().get(i).replace("%north%", data.north).replace("%south%", data.south);
            text = text.setMessage(i, Component.literal(line));
        }
        entity.setText(text, true);
        entity.setWaxed(true);
    }

    // ---- remove ----

    /** What {@link #remove} did: blocks taken away, and places which now hold something else and were left. */
    public record Removal(int removed, List<BlockPos> kept, List<Integer> computers, List<String> domains) {
    }

    private static List<BlockPos> goods(BlockPos origin) {
        return List.of(origin.offset(17, 2, DemoLayout.NORTH_Z - 1), origin.offset(20, 2, DemoLayout.NORTH_Z - 1));
    }

    public Removal remove() {
        if (!data.built()) throw new DemoException("there is no demonstration to remove");
        var level = level();
        loadChunks(level, data.origin);
        var engine = service.engine();
        var kept = new ArrayList<BlockPos>();
        int removed = 0;
        for (var placed : data.blocks.reversed()) {
            var state = level.getBlockState(placed.pos());
            if (state.isAir()) continue;
            if (!BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().equals(placed.block())) {
                kept.add(placed.pos());
                continue;
            }
            // A chest would otherwise spill what is left in it; only what the demonstration put in is taken away.
            if (placed.pos().equals(supplies(data.origin)) && level.getBlockEntity(placed.pos()) instanceof Container c) {
                for (int i = 0; i < c.getContainerSize(); i++) {
                    if (c.getItem(i).is(ModContent.CELLPHONE) || c.getItem(i).is(Items.EMERALD)) {
                        c.setItem(i, ItemStack.EMPTY);
                    }
                }
            }
            // A demonstration of an earlier version had goods in the shop's stock and the bank's vault; what it put
            // there goes too. Its counter and pickup chests hold only what players put in, which stays theirs.
            else if (goods(data.origin).contains(placed.pos())
                    && level.getBlockEntity(placed.pos()) instanceof Container c) {
                for (int i = 0; i < c.getContainerSize(); i++) {
                    if (c.getItem(i).is(Items.DIAMOND) || c.getItem(i).is(Items.APPLE)) c.setItem(i, ItemStack.EMPTY);
                }
            }
            level.setBlock(placed.pos(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL | Block.UPDATE_SUPPRESS_DROPS);
            removed++;
        }
        var released = new ArrayList<String>();
        var registry = engine.registry();
        for (var domain : domains()) {
            for (int id : data.computers.values()) {
                var match = PUBLIC_KEY.matcher(read(id, ".trunkline/keys/" + domain + ".key"));
                // Only a name still held by the demonstration's own key; one handed on to a player stays.
                if (match.find() && engine.locked(() -> match.group(1).equals(registry.owner(domain))
                        && registry.delete(domain))) {
                    released.add(domain);
                    break;
                }
            }
        }
        var computers = List.copyOf(data.computers.values());
        computers.forEach(id -> engine.setProvision(id, null, null));
        data.clear();
        return new Removal(removed, kept, computers, released);
    }

    // ---- status ----

    public record Line(boolean ok, String name, String detail) {
    }

    public List<Line> status() {
        var out = new ArrayList<Line>();
        if (!data.built()) return out;
        var level = level();
        var engine = service.engine();
        long present = data.blocks.stream().filter(p -> level.hasChunkAt(p.pos()) && BuiltInRegistries.BLOCK
                .getKey(level.getBlockState(p.pos()).getBlock()).toString().equals(p.block())).count();
        out.add(new Line(present == data.blocks.size(), "blocks", present + "/" + data.blocks.size()
                + " in place, origin " + data.origin.toShortString() + " in " + data.dimension));
        // Only the racks which were placed: a demonstration built by 1.0.0 has no business district.
        var racks = racks(data.origin).stream().filter(p -> data.blocks.stream().anyMatch(b -> b.pos().equals(p)))
                .map(p -> service.racks().get(Positions.node(level, p))).toList();
        long working = racks.stream().filter(r -> r != null && r.active()).count();
        // Refused racks (the server's quota) leave the demonstration to run only while somebody is near.
        out.add(new Line(working == racks.size(), "racks", working + "/" + racks.size() + " working"));
        data.computers.forEach((name, id) -> {
            // A demonstration built by an earlier version has computers for stations which are gone; they are left alone.
            if (name.equals("diag") || DemoLayout.STATIONS.stream().anyMatch(s -> s.name().equals(name))) {
                out.add(computerLine(level, name, id));
            }
        });
        for (var domain : domains()) {
            var registry = engine.registry();
            boolean owned = engine.locked(() -> registry.owner(domain) != null);
            out.add(new Line(owned, domain, owned ? "registered" : "not registered"));
        }
        for (var base : List.of("access-point", "tower")) out.add(baseLine(level, base));
        // Taking the cellphones is what they are there for, so an emptied chest is not a fault.
        int left = 0;
        if (level.getBlockEntity(position("supplies")) instanceof Container chest) {
            for (int i = 0; i < chest.getContainerSize(); i++) {
                if (chest.getItem(i).is(ModContent.CELLPHONE)) left += chest.getItem(i).getCount();
            }
        }
        out.add(new Line(true, "supplies", left + " cellphones in the chest at "
                + position("supplies").toShortString()));
        return out;
    }

    private Line baseLine(ServerLevel level, String name) {
        var node = service.engine().node(Positions.node(level, position(name)));
        if (node == null) return new Line(false, name, "missing");
        var called = node.attributes().getOrDefault(
                name.equals("tower") ? DeviceSettings.CHANNEL : DeviceSettings.SSID, "unnamed");
        return new Line(true, name, called);
    }

    private List<String> domains() {
        return java.util.stream.Stream.of(data.north, data.south, data.bank, data.shop, data.net, data.town)
                .filter(domain -> !domain.isEmpty()).toList();
    }

    private Line computerLine(ServerLevel level, String name, int id) {
        if (!service.computers().containsKey(id)) {
            return new Line(false, name, "computer " + id + (level.shouldTickBlocksAt(position(name))
                    ? " is off" : " is not running: nobody has its chunk loaded"));
        }
        var state = read(id, ".trunkline/demo.status").strip();
        if (state.isEmpty()) state = "starting";
        var host = service.engine().host(id);
        var address = host.interfaces().stream().filter(i -> i.address() != null)
                .map((InterfaceInfo i) -> i.address().address().toString()).findFirst().orElse("no address");
        var serving = DemoLayout.STATIONS.stream()
                .filter(s -> s.name().equals(name)).map(s -> switch (s.role()) {
            case "web", "app" -> host.listening(80) ? "HTTP" : "no HTTP";
            case "dns" -> udp(id, 53) ? "DNS" : "no DNS";
            default -> "";
        }).findFirst().orElse("");
        boolean ok = state.equals("ready") && !serving.startsWith("no ");
        return new Line(ok, name, "computer " + id + " " + address + " " + state
                + (serving.isEmpty() ? "" : ", " + serving));
    }

    private boolean udp(int id, int port) {
        return service.engine().host(id).sockets().stream()
                .anyMatch(s -> s.type().equals("datagram") && s.localPort() == port);
    }

    private ServerLevel level() {
        var level = server.getLevel(net.minecraft.resources.ResourceKey.create(
                net.minecraft.core.registries.Registries.DIMENSION, ResourceLocation.parse(data.dimension)));
        if (level == null) throw new DemoException("the dimension " + data.dimension + " does not exist");
        return level;
    }

    /** A file from a computer's disk, or an empty string. */
    private String read(int computer, String path) {
        var disk = ComputerCraftAPI.createSaveDirMount(server, "computer/" + computer, DISK);
        try {
            if (disk == null || !disk.exists(path)) return "";
            // The computer may replace the file at any moment, so nothing else is asked about it.
            try (var channel = disk.openForRead(path)) {
                return new String(Channels.newInputStream(channel).readNBytes(4096), StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            return "";
        }
    }
}
