package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.BaseAccess;
import dev.trunkline.core.engine.BlockList;
import dev.trunkline.core.engine.LinkStats;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.phone.Phones;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.device.DeviceNames;
import dev.trunkline.mod.diag.Radio;
import dev.trunkline.mod.gui.screen.RadioScreen;
import dev.trunkline.mod.gui.screen.RadioView;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Access points and radio towers. They differ in what the network is called: an SSID or a channel. */
final class RadioPeripheral extends StationPeripheral {
    private final String nameKey;

    RadioPeripheral(DeviceBlockEntity entity) {
        super(entity);
        nameKey = entity.type() == DeviceType.TOWER ? DeviceSettings.CHANNEL : DeviceSettings.SSID;
    }

    private static NodeSpec node(NetEngine engine, NodePos pos) {
        var node = engine.node(pos);
        if (node == null) throw new NetException("not_found", "the device is not part of the network");
        return node;
    }

    private BaseAccess.Mode mode(NetEngine engine) {
        return engine.locked(() -> engine.baseAccess().mode(pos));
    }

    @Override
    protected void status(NetworkService service, NetEngine engine, Map<String, Object> out) {
        super.status(service, engine, out);
        var node = node(engine, pos);
        out.put(nameKey, node.attribute(nameKey));
        out.put("range", Radio.range(engine, node));
        out.put("clients", engine.clients(pos).size());
    }

    @Override
    protected void redact(Map<String, Object> out) {
        out.remove("clients");
    }

    /** The key itself is never returned. With the device unlocked also where it stands in the network. */
    @Override
    protected void facts(NetworkService service, NetEngine engine, IComputerAccess computer, Map<String, Object> out) {
        var node = node(engine, pos);
        if (mayLook(engine, computer)) {
            out.put("secured", !node.attribute(DeviceSettings.KEY).isEmpty());
            out.put("carrier", node.attribute(DeviceSettings.CARRIER));
            out.put("joining", mode(engine).name().toLowerCase(Locale.ROOT));
        }
        if (!engine.isUnlocked(computer.getID(), pos)) return;
        out.put("wired", engine.reachesRouter(pos));
        if (node.kind() != NodeKind.TOWER) return;
        out.put("masts", Radio.masts(engine, pos));
        out.put("maxMasts", engine.limits().maxMasts);
        out.put("mastRange", engine.limits().mastRange);
        out.put("nearby", RadioScreen.nearby(engine, node).stream().map(n -> Map.of(
                "channel", n.channel(), "towers", n.towers(), "yours", n.yours(), "distance", n.distance()))
                .toList());
        out.put("links", RadioScreen.linked(engine, node).stream().map(l -> Map.of(
                "x", l.pos().getX(), "y", l.pos().getY(), "z", l.pos().getZ(), "distance", l.distance(),
                "direction", l.direction())).toList());
    }

    @Override
    protected Set<String> keys() {
        return Set.of(nameKey, "key", DeviceSettings.CARRIER, "joining");
    }

    /** An empty key or carrier removes it; {@code joining} is "key" or "carriers". */
    @Override
    protected Setting settings(Map<?, ?> table) throws LuaException {
        var changes = new HashMap<String, String>();
        for (var field : List.of(nameKey, "key", DeviceSettings.CARRIER)) {
            if (!table.containsKey(field)) continue;
            var value = string(table, field);
            if (field.equals("key")) {
                if (value.length() > DeviceSettings.MAX_KEY) throw new LuaException("key is at most 64 bytes");
                changes.put(field, value.isEmpty() ? null : value);
            } else if (field.equals(DeviceSettings.CARRIER)) {
                if (!value.isEmpty() && !DeviceSettings.validCarrier(value)) {
                    throw new LuaException("carrier is a domain or an address");
                }
                changes.put(field, value.isEmpty() ? null : value);
            } else {
                if (value.isEmpty() || value.length() > DeviceSettings.MAX_NAME) {
                    throw new LuaException(field + " is 1..32 bytes");
                }
                if (value.chars().anyMatch(c -> c == 0xA7 || Character.isISOControl(c))) {
                    throw new LuaException(field + " cannot contain control or formatting characters");
                }
                changes.put(field, value);
            }
        }
        var joining = table.containsKey("joining") ? string(table, "joining") : null;
        return (service, engine, computer) -> {
            if (changes.isEmpty() && joining == null) return () -> {
            };
            requireUnlocked(engine, computer);
            var now = mode(engine);
            var wanted = joining == null ? now : switch (joining) {
                case "key" -> BaseAccess.Mode.KEY;
                case "carriers" -> BaseAccess.Mode.CARRIERS;
                default -> throw new NetException("invalid", "joining is key or carriers");
            };
            boolean secured = changes.containsKey("key") ? changes.get("key") != null
                    : !node(engine, pos).attribute(DeviceSettings.KEY).isEmpty();
            if (wanted == BaseAccess.Mode.CARRIERS && secured) {
                throw new NetException("conflict", joining == null ? "joining is by carrier; set joining to key first"
                        : "remove the key first; subscribers have none");
            }
            return () -> {
                if (!changes.isEmpty()) service.changeSettings(pos, changes);
                if (joining != null) {
                    engine.locked(() -> {
                        engine.baseAccess().setMode(pos, wanted);
                        return null;
                    });
                }
            };
        };
    }

    // ---- devices ----

    /** The clients; with the device unlocked also those which are blocked. */
    private Map<DeviceId, Map<String, Object>> rows(NetworkService service, NetEngine engine,
            IComputerAccess computer) {
        var labels = DeviceLabels.read(engine, pos);
        var shown = new HashMap<String, RadioView.Client>();
        RadioScreen.clients(service, pos, at -> DeviceNames.heard(service, computer.getID(), at))
                .forEach(c -> shown.put(c.device(), c));
        var out = new LinkedHashMap<DeviceId, Map<String, Object>>();
        for (var client : engine.clients(pos)) {
            var row = new LinkedHashMap<String, Object>();
            boolean phone = client.hostId() >= Phones.HANDHELD_HOSTS;
            row.put("deviceId", client.device().toString());
            row.put("kind", phone ? "phone" : "wireless");
            if (!phone) row.put("computer", client.hostId());
            row.put("interface", client.interfaceName());
            var more = shown.get(client.device().toString());
            if (more != null) {
                if (!more.name().isEmpty()) row.put("name", more.name());
                if (!more.address().isEmpty()) row.put("address", more.address());
                row.put("distance", more.distance());
            }
            var label = labels.get(client.device());
            if (label != null) row.put("name", label);
            row.put("online", true);
            row.put("attached", true);
            row.put("blocked", false);
            row.put("state", "open");
            out.put(client.device(), row);
        }
        if (!engine.isUnlocked(computer.getID(), pos)) return out;
        BlockList.parse(node(engine, pos).attribute(BlockList.ATTRIBUTE)).forEach((id, name) -> {
            var row = out.computeIfAbsent(id, k -> {
                var table = new LinkedHashMap<String, Object>();
                table.put("deviceId", k.toString());
                table.put("kind", "away");
                table.put("online", false);
                table.put("attached", false);
                return table;
            });
            var label = labels.getOrDefault(id, name);
            if (!label.isEmpty()) row.put("name", label);
            row.put("blocked", true);
            row.put("state", "blocked");
        });
        return out;
    }

    /** {@code devices({only = "online"|"blocked", page = })}: 64 to a page. */
    @LuaFunction(mainThread = true)
    public final Object[] devices(IComputerAccess computer, IArguments args) throws LuaException {
        Map<?, ?> options = args.optTable(0).orElse(Map.of());
        only(options, Set.of("only", "page"));
        var only = options.containsKey("only") ? string(options, "only") : "all";
        int page = SwitchPeripheral.page(options);
        return reply((service, engine) -> {
            requireRead(engine, computer);
            if (only.equals("blocked")) requireUnlocked(engine, computer);
            var rows = rows(service, engine, computer).values();
            List<Map<String, Object>> chosen = switch (only) {
                case "all" -> List.copyOf(rows);
                case "online" -> rows.stream().filter(r -> Boolean.TRUE.equals(r.get("online"))).toList();
                case "blocked" -> rows.stream().filter(r -> Boolean.TRUE.equals(r.get("blocked"))).toList();
                default -> throw new NetException("invalid", "only is online or blocked");
            };
            return one(DeviceTables.page(chosen, page));
        });
    }

    /** {@code device(idOrAddress)} */
    @LuaFunction(mainThread = true)
    public final Object[] device(IComputerAccess computer, String idOrAddress) throws LuaException {
        return reply((service, engine) -> {
            var rows = rows(service, engine, computer);
            var row = idOrAddress.indexOf('.') >= 0
                    ? rows.values().stream().filter(r -> idOrAddress.equals(r.get("address"))).findFirst().orElse(null)
                    : rows.get(DeviceId.parse(idOrAddress));
            if (row == null || !itself(engine, computer, DeviceId.parse((String) row.get("deviceId")))) {
                requireRead(engine, computer);
            }
            if (row == null) throw new NetException("not_found", "no such device is here");
            return one(row);
        });
    }

    /**
     * {@code setDevice(deviceId, {blocked=, name=}|false)}: only a connected client can be blocked, as on the screen.
     * {@code false} lifts a block and forgets the name.
     */
    @LuaFunction(mainThread = true)
    public final Object[] setDevice(IComputerAccess computer, IArguments args) throws LuaException {
        var deviceId = args.getString(0);
        boolean forget = Boolean.FALSE.equals(args.get(1));
        Map<?, ?> table = forget ? Map.of() : args.getTable(1);
        only(table, Set.of("blocked", "name"));
        var blocked = table.containsKey("blocked") ? bool(table, "blocked") : null;
        var name = table.containsKey("name") ? string(table, "name") : null;
        return reply((service, engine) -> {
            requireUnlocked(engine, computer);
            node(engine, pos);
            var id = DeviceId.parse(deviceId);
            var checked = name == null ? null : DeviceLabels.check(engine, pos, id, name);
            var list = BlockList.parse(node(engine, pos).attribute(BlockList.ATTRIBUTE));
            boolean listed = list.containsKey(id);
            boolean named = DeviceLabels.read(engine, pos).containsKey(id);
            if (forget && !listed && !named) {
                throw new NetException("not_found", "nothing is kept here about that device");
            }
            if (Boolean.FALSE.equals(blocked) && !listed) {
                throw new NetException("not_found", "that device is not blocked here");
            }
            if (Boolean.TRUE.equals(blocked) && !listed) {
                if (engine.clients(pos).stream().noneMatch(c -> c.device().equals(id))) {
                    throw new NetException("not_found", "that device is not connected here; block it while it is");
                }
                if (list.size() >= BlockList.MAX) throw new NetException("limit", "the block list is full");
            }
            budget(engine, computer);
            if ((forget || Boolean.FALSE.equals(blocked)) && listed) RadioScreen.unblock(service, pos, id);
            if (Boolean.TRUE.equals(blocked) && !listed) RadioScreen.block(service, pos, id);
            if (checked != null) DeviceLabels.write(service, pos, id, checked);
            if (forget && named) DeviceLabels.write(service, pos, id, "");
            var row = rows(service, engine, computer).get(id);
            return one(row == null ? (Object) true : row);
        });
    }

    /** Counts by minute of the base, or with {@code {carrier=}} of one lease. */
    @LuaFunction
    public final Object[] history(IComputerAccess computer, IArguments args) throws LuaException {
        Map<?, ?> table = args.count() < 1 || args.get(0) == null ? Map.of() : args.getTable(0);
        only(table, Set.of("carrier"));
        var carrier = table.get("carrier") == null ? null : string(table, "carrier").toLowerCase(Locale.ROOT);
        int minutes = args.optInt(1, LinkStats.MINUTES);
        return reply((service, engine) -> {
            requireUnlocked(engine, computer);
            var key = carrier == null ? new LinkStats.Key(LinkStats.Kind.BASE, pos.toString(), "")
                    : new LinkStats.Key(LinkStats.Kind.LEASE, pos.toString(), carrier);
            return one(engine.locked(() -> Monitoring.table(engine.linkStats(), key, minutes)));
        });
    }

    // ---- carriers ----

    /** A lease as programs see it, with the words of a customer record. A limit which is none is false. */
    private static Map<String, Object> leaseTable(BaseAccess.Lease lease, long now) {
        var out = new LinkedHashMap<String, Object>();
        out.put("name", lease.carrier());
        out.put("down", lease.rate() == 0 ? (Object) false : lease.rate());
        out.put("up", lease.rate() == 0 ? (Object) false : lease.rate());
        out.put("bytes", lease.allowance() < 0 ? (Object) false : lease.allowance());
        out.put("ends", lease.until() == 0 ? (Object) false : lease.until());
        out.put("blocked", lease.suspended());
        out.put("announce", lease.announce());
        out.put("state", lease.state(now));
        out.put("revision", lease.revision());
        out.put("used", Map.of("down", lease.down(), "up", lease.up()));
        return out;
    }

    /** The carriers this base leases to. */
    @LuaFunction
    public final Object[] carriers(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            requireUnlocked(engine, computer);
            long now = engine.wallClock();
            return one(engine.locked(() -> engine.baseAccess().leases(pos)).stream()
                    .map(lease -> leaseTable(lease, now)).toList());
        });
    }

    private static BaseAccess.Change change(Map<?, ?> table) throws LuaException {
        only(table, Set.of("down", "up", "bytes", "ends", "blocked", "announce", "addBytes", "addSeconds"));
        Long rate = table.containsKey("down") ? limit(table, "down", 0) : null;
        if (table.containsKey("up")) {
            long up = limit(table, "up", 0);
            if (rate != null && rate != up) {
                throw new NetException("invalid", "a lease has one meter for both directions: give one speed");
            }
            rate = up;
        }
        return new BaseAccess.Change(rate, table.containsKey("bytes") ? limit(table, "bytes", -1) : null,
                table.containsKey("ends") ? limit(table, "ends", 0) : null,
                table.containsKey("blocked") ? bool(table, "blocked") : null,
                table.containsKey("announce") ? bool(table, "announce") : null,
                table.containsKey("addBytes") ? amount(table, "addBytes") : 0,
                table.containsKey("addSeconds") ? amount(table, "addSeconds") : 0);
    }

    /**
     * {@code setCarrier(name, changes|false [, {requestId=, revision=}])}: makes or changes the lease of a carrier;
     * only named fields change, all of them or none. {@code addBytes} and {@code addSeconds} need a requestId.
     * {@code false} removes the lease.
     */
    @LuaFunction(mainThread = true)
    public final Object[] setCarrier(IComputerAccess computer, IArguments args) throws LuaException {
        var carrier = args.getString(0).toLowerCase(Locale.ROOT);
        boolean remove = Boolean.FALSE.equals(args.get(1));
        Map<?, ?> table = remove ? Map.of() : args.getTable(1);
        Map<?, ?> options = args.optTable(2).orElse(Map.of());
        only(options, Set.of("requestId", "revision"));
        var request = options.containsKey("requestId")
                ? CustomerBook.checkRequestId(string(options, "requestId")) : null;
        long revision = options.containsKey("revision") ? amount(options, "revision") : -1;
        var change = remove ? null : change(table);
        return reply((service, engine) -> {
            requireUnlocked(engine, computer);
            node(engine, pos);
            if (remove && request != null) throw new NetException("invalid", "removing a lease takes no requestId");
            if (request == null) {
                budget(engine, computer);
            } else {
                service.requireRequestRoom(pos, request);
                DeviceWatch.changedBy(pos, computer.getID());
            }
            if (remove) {
                var gone = engine.locked(() -> engine.baseAccess().removeLease(pos, carrier, revision));
                return one(leaseTable(gone, engine.wallClock()));
            }
            var result = engine.locked(() -> engine.baseAccess().change(pos, carrier, change,
                    new CustomerBook.Options(request, revision), engine.wallClock()));
            var out = leaseTable(result.lease(), engine.wallClock());
            if (request == null) return one(out);
            out.put("requestId", request);
            out.put("repeated", result.repeated());
            if (!result.repeated()) service.requestApplied(pos, request);
            if (!service.keepGrant(!result.repeated())) {
                return new Object[] { null, "storage_full",
                        "it is on but could not be saved yet; ask again with the same requestId" };
            }
            return one(out);
        });
    }

    /** Who used the base lately as a subscriber of a carrier. */
    @LuaFunction
    public final Object[] subscribers(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            requireUnlocked(engine, computer);
            return one(engine.locked(() -> engine.baseAccess().subscribers(pos)).stream().map(s -> {
                var out = new LinkedHashMap<String, Object>();
                out.put("sim", s.sim().toString());
                out.put("carrier", s.carrier());
                out.put("number", s.number());
                out.put("up", s.up());
                out.put("down", s.down());
                out.put("lastSeen", s.lastSeen());
                return out;
            }).toList());
        });
    }

    @Override
    List<AutoCloseable> listen(NetEngine engine) {
        return List.of(
                engine.baseAccess().observe(notice -> {
                    if (!notice.base().equals(pos)) return;
                    var table = new LinkedHashMap<String, Object>();
                    table.put("action", switch (notice.state()) {
                        case "ended", "used_up" -> notice.state();
                        default -> "service";
                    });
                    table.put("deviceId", String.valueOf(engine.deviceId(pos)));
                    table.put("carrier", notice.carrier());
                    table.put("state", notice.state());
                    events.send(engine, pos, "trunkline_device", table);
                }),
                engine.linkStats().observe(alert -> {
                    var key = alert.subject();
                    if (key.id().equals(pos.toString())
                            && (key.kind() == LinkStats.Kind.BASE || key.kind() == LinkStats.Kind.LEASE)) {
                        events.send(engine, pos, "trunkline_link_alert", key.peer(),
                                alert.kind().name().toLowerCase(Locale.ROOT));
                    }
                }));
    }

    private static void only(Map<?, ?> table, Set<String> allowed) throws LuaException {
        for (var key : table.keySet()) {
            if (!(key instanceof String name && allowed.contains(name))) throw new LuaException("unknown field " + key);
        }
    }

    private static long amount(Map<?, ?> table, String key) {
        if (table.get(key) instanceof Double d && d == Math.rint(d) && d >= 0 && d <= CustomerBook.MAX_ENDS) {
            return d.longValue();
        }
        throw new NetException("invalid", key + " is a whole number");
    }

    private static long limit(Map<?, ?> table, String key, long none) {
        return Boolean.FALSE.equals(table.get(key)) ? none : amount(table, key);
    }
}
