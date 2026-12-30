package dev.trunkline.mod.gui.screen;

import static dev.trunkline.mod.gui.screen.Screens.Result.done;
import static dev.trunkline.mod.gui.screen.Screens.Result.refused;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.BaseAccess;
import dev.trunkline.core.engine.BlockList;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.diag.Radio;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import net.minecraft.core.BlockPos;

/** The state and the actions of the access point and radio tower screens. */
public final class RadioScreen {
    private static final int LIST_LIMIT = 200;

    private RadioScreen() {
    }

    private static String networkName(NodeSpec node) {
        return node.attribute(node.kind() == NodeKind.TOWER ? DeviceSettings.CHANNEL : DeviceSettings.SSID);
    }

    /** A name as it is drawn: without control characters or Minecraft's formatting marker. */
    private static String shown(String name) {
        return name.replaceAll("[\\p{Cntrl}\u00A7]", "");
    }

    static RadioView view(NetworkService service, BlockPos block, NodePos pos, boolean manage,
            Function<NodePos, String> own) {
        var engine = service.engine();
        var node = engine.node(pos);
        boolean tower = node != null && node.kind() == NodeKind.TOWER;
        var name = node == null ? "" : shown(networkName(node));
        boolean secured = node != null && !node.attribute(DeviceSettings.KEY).isEmpty();
        var carrier = node == null ? "" : node.attribute(DeviceSettings.CARRIER);
        var blockedText = node == null ? "" : node.attribute(BlockList.ATTRIBUTE);
        int range = node == null ? 0 : Radio.range(engine, node);
        boolean wired = node != null && engine.reachesRouter(pos);
        var clients = node == null || !manage ? List.<RadioView.Client>of() : clients(service, pos, own);
        var blocked = manage ? BlockList.parse(blockedText).entrySet().stream()
                .map(e -> new RadioView.Blocked(e.getKey().toString(), e.getValue())).toList()
                : List.<RadioView.Blocked>of();
        var nearby = tower && manage ? nearby(engine, node) : List.<RadioView.Nearby>of();
        var linked = tower && manage ? linked(engine, node) : List.<RadioView.Linked>of();
        boolean password = node != null && manage && engine.hasDevicePassword(pos);
        int connected = node == null ? 0 : engine.clients(pos).size();
        Health health;
        if (!wired) {
            var problem = Health.Msg.of("problem.radio_unwired");
            health = new Health(Health.Level.ATTENTION, Health.Msg.of("health.radio_unwired"),
                    List.of(new Health.Problem(problem, Health.Fix.SHOW_HELP, -1)));
        } else {
            health = new Health(Health.Level.ONLINE, connected == 0 ? Health.Msg.of("health.radio_empty")
                    : connected == 1 ? Health.Msg.of("health.radio_one")
                    : Health.Msg.of("health.radio_many", connected), List.of());
        }
        // The password is not part of the revision: a hash of it would tell a client something about it.
        var access = engine.locked(() -> engine.baseAccess().mode(pos));
        var leases = manage ? engine.locked(() -> leaseRows(engine, pos)) : List.<RadioView.LeaseRow>of();
        int revision = Objects.hash(name, secured, carrier, blockedText, password, access.name(),
                leases.stream().map(RadioView.LeaseRow::carrier).toList()) & 0x7FFFFFFF;
        return new RadioView(block, manage, revision, health, name, tower, secured, carrier, range,
                tower ? Radio.masts(engine, pos) : 0, engine.limits().maxMasts, engine.limits().mastRange, wired,
                clients, blocked, nearby, linked, password,
                manage && engine.deviceId(pos) != null ? engine.deviceId(pos).toString() : "",
                access == BaseAccess.Mode.CARRIERS, leases);
    }

    private static List<RadioView.LeaseRow> leaseRows(NetEngine engine, NodePos pos) {
        long now = engine.wallClock();
        return engine.baseAccess().leases(pos).stream().limit(64)
                .map(l -> new RadioView.LeaseRow(l.carrier(), l.rate(), l.allowance(), l.state(now), l.up() + l.down()))
                .toList();
    }

    public static List<RadioView.Client> clients(NetworkService service, NodePos pos,
            Function<NodePos, String> own) {
        var engine = service.engine();
        var segment = engine.segmentOf(pos);
        var out = new ArrayList<RadioView.Client>();
        for (var client : engine.clients(pos)) {
            if (out.size() >= LIST_LIMIT) break;
            var device = segment.devices().stream().filter(d -> d.id().equals(client.device())).findFirst()
                    .orElse(null);
            var address = device == null || device.address() == null ? "" : device.address().toString();
            var at = engine.wirelessPosition(client.device());
            boolean phone = client.hostId() >= dev.trunkline.core.phone.Phones.HANDHELD_HOSTS;
            out.add(new RadioView.Client(client.device().toString(),
                    clientName(service, segment, client, own), phone ? -1 : client.hostId(), address,
                    at == null ? 0 : (int) Math.round(at.distance(pos))));
        }
        out.sort((a, b) -> Integer.compare(a.distance(), b.distance()));
        return out;
    }

    /** The router's name for the device, else its own, else the computer's label, else nothing. */
    private static String clientName(NetworkService service, NetEngine.Segment segment, NetEngine.Client client,
            Function<NodePos, String> own) {
        var named = segment.names().getOrDefault(client.device(), "");
        if (named.isEmpty()) named = own.apply(service.engine().blockOf(client.device()));
        if (!named.isEmpty()) return named;
        var computer = service.computers().get(client.hostId());
        var label = computer == null || computer.getLabel() == null ? "" : computer.getLabel();
        label = label.replaceAll("[\\p{Cntrl}\u00A7]", "");
        return label.length() > RouterState.MAX_NAME ? label.substring(0, RouterState.MAX_NAME) : label;
    }

    public static List<RadioView.Nearby> nearby(NetEngine engine, NodeSpec own) {
        int reach = 2 * (engine.limits().towerRange + engine.limits().maxMasts * engine.limits().mastRange);
        var found = new LinkedHashMap<String, RadioView.Nearby>();
        var others = new ArrayList<>(engine.nodesOfKind(NodeKind.TOWER));
        others.removeIf(o -> o.pos().equals(own.pos()) || !o.pos().dim().equals(own.pos().dim())
                || o.pos().distance(own.pos()) > reach || networkName(o).isEmpty());
        others.sort((a, b) -> Double.compare(a.pos().distance(own.pos()), b.pos().distance(own.pos())));
        for (var other : others) {
            var channel = shown(networkName(other));
            boolean yours = !other.attribute(DeviceSettings.OWNER).isEmpty()
                    && other.attribute(DeviceSettings.OWNER).equals(own.attribute(DeviceSettings.OWNER));
            var old = found.get(channel);
            found.put(channel, old == null
                    ? new RadioView.Nearby(channel, 1, yours, (int) Math.round(other.pos().distance(own.pos())))
                    : new RadioView.Nearby(channel, old.towers() + 1, old.yours() && yours, old.distance()));
        }
        return found.values().stream().limit(20).toList();
    }

    /** The towers this one has a radio link with, by the network's own rule. */
    public static List<RadioView.Linked> linked(NetEngine engine, NodeSpec own) {
        var out = new ArrayList<RadioView.Linked>();
        for (var other : engine.nodesOfKind(NodeKind.TOWER)) {
            if (out.size() >= LIST_LIMIT) break;
            if (other.pos().equals(own.pos()) || !networkName(other).equals(networkName(own))
                    || !other.attribute(DeviceSettings.KEY).equals(own.attribute(DeviceSettings.KEY))) {
                continue;
            }
            double distance = own.pos().distance(other.pos());
            if (distance > Math.min(Radio.range(engine, own), Radio.range(engine, other))) continue;
            int dx = other.pos().x() - own.pos().x(), dz = other.pos().z() - own.pos().z();
            var direction = Math.abs(dx) >= Math.abs(dz) ? dx >= 0 ? "east" : "west" : dz >= 0 ? "south" : "north";
            out.add(new RadioView.Linked(Positions.block(other.pos()), (int) Math.round(distance), direction));
        }
        out.sort((a, b) -> Integer.compare(a.distance(), b.distance()));
        return out;
    }

    /** Blocks a connected client; "" if it is done, else why not: "not_connected" or "block_full". */
    public static String block(NetworkService service, NodePos pos, DeviceId id) {
        var engine = service.engine();
        var client = engine.clients(pos).stream().filter(c -> c.device().equals(id)).findFirst().orElse(null);
        if (client == null) return "not_connected";
        var list = BlockList.parse(engine.node(pos).attribute(BlockList.ATTRIBUTE));
        if (list.size() >= BlockList.MAX) return "block_full";
        // Kept with the block list, so a device with a password is not named in it.
        var name = clientName(service, engine.segmentOf(pos), client, at -> at == null
                || dev.trunkline.mod.gui.Access.hasPassword(service, at) ? ""
                        : dev.trunkline.mod.device.DeviceNames.of(service, at));
        list.put(id, name);
        service.changeSettings(pos, Map.of(BlockList.ATTRIBUTE, BlockList.format(list)));
        return "";
    }

    /** False if the device was not blocked. */
    public static boolean unblock(NetworkService service, NodePos pos, DeviceId id) {
        var list = BlockList.parse(service.engine().node(pos).attribute(BlockList.ATTRIBUTE));
        if (list.remove(id) == null) return false;
        service.changeSettings(pos, Collections.singletonMap(BlockList.ATTRIBUTE,
                list.isEmpty() ? null : BlockList.format(list)));
        return true;
    }

    static Screens.Result act(NetworkService service, NodePos pos, ScreenAction action) {
        var engine = service.engine();
        var node = engine.node(pos);
        if (node == null) return refused("invalid");
        boolean tower = node.kind() == NodeKind.TOWER;
        if (action instanceof ScreenAction.SetName set) {
            var name = RouterState.checkName(set.name());
            if (name.isEmpty()) return refused("name_empty");
            service.changeSettings(pos, Map.of(tower ? DeviceSettings.CHANNEL : DeviceSettings.SSID, name));
            return done("saved");
        }
        if (action instanceof ScreenAction.SetPassword set) {
            dev.trunkline.mod.net.Managed.setDevicePassword(service, pos, set.password());
            return done(set.password().isEmpty() ? "password_removed" : "password_set");
        }
        if (action instanceof ScreenAction.SetAccess set) {
            if (set.carriers() && !node.attribute(DeviceSettings.KEY).isEmpty()) {
                throw new NetException("conflict", "Remove the password first; subscribers have none.");
            }
            engine.locked(() -> {
                engine.baseAccess().setMode(pos, set.carriers() ? BaseAccess.Mode.CARRIERS : BaseAccess.Mode.KEY);
                return null;
            });
            return done("saved");
        }
        if (action instanceof ScreenAction.SetLease set) {
            var carrier = set.carrier().strip().toLowerCase(Locale.ROOT);
            engine.locked(() -> {
                // Changing a lease keeps what the computer set: its end and whether it is announced.
                var old = engine.baseAccess().leases(pos).stream().filter(l -> l.carrier().equals(carrier)).findFirst();
                engine.baseAccess().setLease(pos, carrier, set.rate(), set.allowance(),
                        old.map(BaseAccess.Lease::until).orElse(0L), old.map(BaseAccess.Lease::announce).orElse(true));
                return null;
            });
            return done("saved");
        }
        if (action instanceof ScreenAction.ChangeLease change) {
            engine.locked(() -> {
                switch (change.step()) {
                    case SUSPEND -> engine.baseAccess().suspendLease(pos, change.carrier(), true);
                    case RESUME -> engine.baseAccess().suspendLease(pos, change.carrier(), false);
                    case REMOVE -> engine.baseAccess().removeLease(pos, change.carrier());
                }
                return null;
            });
            return done("saved");
        }
        if (!(action instanceof ScreenAction.Wireless wireless)) return refused("invalid");
        switch (wireless.action()) {
            case WirelessAction.SetSecurity set -> {
                if (set.open()) {
                    service.changeSettings(pos, Collections.singletonMap(DeviceSettings.KEY, null));
                    return done("password_removed");
                }
                if (set.key().isEmpty() || set.key().length() > DeviceSettings.MAX_KEY
                        || set.key().chars().anyMatch(Character::isISOControl)) {
                    return refused("key");
                }
                if (engine.locked(() -> engine.baseAccess().mode(pos)) == BaseAccess.Mode.CARRIERS) {
                    throw new NetException("conflict", "Access is by carrier; switch that off first.");
                }
                service.changeSettings(pos, Map.of(DeviceSettings.KEY, set.key()));
                return done("password_set");
            }
            case WirelessAction.SetCarrier set -> {
                var carrier = set.carrier().strip();
                if (!carrier.isEmpty() && !DeviceSettings.validCarrier(carrier)) return refused("carrier");
                service.changeSettings(pos, Collections.singletonMap(DeviceSettings.CARRIER,
                        carrier.isEmpty() ? null : carrier));
                return done("saved");
            }
            case WirelessAction.Block block -> {
                var refusal = block(service, pos, DeviceId.parse(block.device()));
                return refusal.isEmpty() ? done("blocked") : refused(refusal);
            }
            case WirelessAction.Unblock unblock -> {
                return unblock(service, pos, DeviceId.parse(unblock.device())) ? done("unblocked")
                        : refused("not_blocked");
            }
            default -> {
                return refused("invalid");
            }
        }
    }
}
