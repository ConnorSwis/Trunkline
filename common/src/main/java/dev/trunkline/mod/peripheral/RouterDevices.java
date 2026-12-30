package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.device.CableGuard;
import dev.trunkline.mod.gui.screen.SwitchScreen;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** The devices and customers of a router, one record each. */
abstract class RouterDevices extends RouterBase {
    private static final Set<String> SERVICE = Set.of("down", "up", "bytes", "ends", "allow", "service", "addBytes",
            "addSeconds");

    RouterDevices(DeviceBlockEntity entity) {
        super(entity);
    }

    // ---- reading ----

    /** A record as programs see it. A limit which is none is false; without service none of its fields are there. */
    static Map<String, Object> recordTable(CustomerBook.Record record) {
        var out = new LinkedHashMap<String, Object>();
        out.put("deviceId", record.device().toString());
        if (!record.name().isEmpty()) out.put("name", record.name());
        if (record.address() != null) out.put("address", record.address().toString());
        out.put("blocked", record.blocked());
        out.put("service", record.service());
        if (record.service()) {
            out.put("down", record.down() == 0 ? (Object) false : record.down());
            out.put("up", record.up() == 0 ? (Object) false : record.up());
            out.put("bytes", record.bytes() < 0 ? (Object) false : record.bytes());
            out.put("ends", record.ends() == 0 ? (Object) false : record.ends());
            out.put("allow", record.allow().stream().map(CustomerBook.Kind::word).toList());
        }
        out.put("revision", record.revision());
        out.put("used", Map.of("down", record.usedDown(), "up", record.usedUp()));
        return out;
    }

    /** Every device of the router: on its networks, customers, waiting ones, and records of ones which are away. */
    private Map<DeviceId, Map<String, Object>> rows(NetworkService service, NetEngine engine,
            IComputerAccess computer) {
        return rows(service, engine, computer, null);
    }

    /** As {@link #rows(NetworkService, NetEngine, IComputerAccess)}; with {@code only}, that device's row alone. */
    private Map<DeviceId, Map<String, Object>> rows(NetworkService service, NetEngine engine,
            IComputerAccess computer, DeviceId only) {
        var router = engine.router(pos);
        int hidden = homeOnly(engine, computer) ? wanPort(engine) : -1;
        var out = new LinkedHashMap<DeviceId, Map<String, Object>>();
        var away = new ArrayList<DeviceId>();
        for (var device : router.devices()) {
            if (device.attached() && device.port() == hidden) continue;
            var row = SwitchScreen.row(service, device, "", "", false,
                    at -> dev.trunkline.mod.device.DeviceNames.heard(service, computer.getID(), at));
            var table = new LinkedHashMap<String, Object>();
            table.put("deviceId", row.id());
            table.put("kind", word(row.kind()));
            if (device.port() >= 0) table.put("side", side(device.port()));
            if (!row.address().isEmpty()) table.put("lease", Map.of("address", row.address()));
            if (!row.label().isEmpty()) table.put("label", row.label());
            if (row.computer() >= 0) table.put("computer", row.computer());
            table.put("online", row.online());
            table.put("attached", row.attached());
            out.put(device.id(), table);
            if (!device.attached()) away.add(device.id());
        }
        var id = router.deviceId();
        // Houses are no computers on a network of the router: they are its customers by their home router.
        for (var session : engine.locked(() -> engine.lines().sessions(id))) {
            if (!session.kind().equals("home") || session.port() == hidden) continue;
            var table = out.computeIfAbsent(session.customer(), k -> new LinkedHashMap<>());
            table.put("deviceId", session.customer().toString());
            table.put("kind", "house");
            table.put("side", side(session.port()));
            table.put("lease", Map.of("address", session.address().toString()));
            table.put("online", true);
            table.put("attached", true);
            away.remove(session.customer());
        }
        for (var lease : router.leases()) {
            var table = out.get(lease.lease().client());
            if (table != null && lease.port() != hidden) {
                table.put("lease", Map.of("address", lease.lease().address().toString(), "expires",
                        lease.secondsLeft()));
            }
        }
        for (var waiting : engine.waiting(pos)) {
            out.computeIfAbsent(waiting.id(), k -> {
                var table = new LinkedHashMap<String, Object>();
                table.put("deviceId", k.toString());
                table.put("kind", word(waiting.kind()));
                table.put("online", true);
                table.put("attached", true);
                return table;
            });
        }
        if (only != null) out.keySet().removeIf(device -> !device.equals(only));
        out.forEach((device, table) -> facts(service, engine, computer, device, table));
        return out;
    }

    /** What the router's record and approval say of a device, added to its row. */
    private void facts(NetworkService service, NetEngine engine, IComputerAccess computer, DeviceId device,
            Map<String, Object> table) {
        var router = engine.router(pos);
        var record = router.record(device);
        if (record != null) {
            var values = recordTable(record);
            table.putAll(values);
            table.put("lastSeen", record.lastSeen());
        } else {
            table.put("blocked", false);
            table.put("service", false);
        }
        if (router.barred().contains(device)) table.put("blocked", true);
        if (engine.approval(pos)) table.put("approved", engine.approved(pos).contains(device));
        table.put("state", router.status(device).word());
        var block = engine.blockOf(device);
        var node = block == null ? null : engine.node(block);
        if (node != null) {
            var uuid = node.attribute(DeviceSettings.OWNER);
            var name = uuid.isEmpty() ? "" : CableGuard.name(service.server(), uuid);
            if (!name.isEmpty()) table.put("owner", name);
        }
    }

    /** The device with this id, or with this address now or reserved. */
    private DeviceId find(NetEngine engine, String idOrAddress) {
        if (idOrAddress.indexOf('.') < 0) return DeviceId.parse(idOrAddress);
        var address = Ip4.parse(idOrAddress);
        var router = engine.router(pos);
        var found = router.deviceAt(address);
        if (found != null) return found;
        for (var session : engine.locked(() -> engine.lines().sessions(router.deviceId()))) {
            if (session.address().equals(address)) return session.customer();
        }
        return router.records().stream().filter(r -> address.equals(r.address())).map(CustomerBook.Record::device)
                .findFirst().orElseThrow(() -> new NetException("not_found", "no device here has that address"));
    }

    /** With the home password, a device on the provider's side is out of reach. */
    private void requireHouse(NetEngine engine, IComputerAccess computer, DeviceId id) {
        int wan = wanPort(engine);
        if (homeOnly(engine, computer)
                && engine.router(pos).devices().stream().anyMatch(d -> d.id().equals(id) && d.port() == wan)) {
            throw new NetException("denied", "that device is on the provider's side; the home password does not"
                    + " reach it");
        }
    }

    /**
     * {@code devices({only = "customers"|"waiting"|"online", page = })}: every device, or those with a record, those
     * waiting for approval or those online; 64 to a page.
     */
    @LuaFunction(mainThread = true)
    public final Object[] devices(IComputerAccess computer, IArguments args) throws LuaException {
        Map<?, ?> options = args.optTable(0).orElse(Map.of());
        fields(options, Set.of("only", "page"));
        var only = options.containsKey("only") ? text(options, "only") : "all";
        int page = (int) Math.min(Integer.MAX_VALUE, amount(options, "page", 1));
        return reply((service, engine) -> {
            requireHomeRead(engine, computer);
            var rows = rows(service, engine, computer);
            Collection<Map<String, Object>> chosen = switch (only) {
                case "all" -> rows.values();
                case "customers" -> {
                    var set = engine.router(pos).records().stream().map(CustomerBook.Record::device)
                            .collect(Collectors.toSet());
                    // A record of a device which is nowhere near has its row too.
                    for (var id : set) {
                        rows.computeIfAbsent(id, k -> away(service, engine, computer, k));
                    }
                    yield rows.entrySet().stream().filter(e -> set.contains(e.getKey())).map(Map.Entry::getValue)
                            .toList();
                }
                case "waiting" -> {
                    var waiting = engine.waiting(pos).stream().map(w -> w.id()).collect(Collectors.toSet());
                    yield rows.entrySet().stream().filter(e -> waiting.contains(e.getKey())).map(Map.Entry::getValue)
                            .toList();
                }
                case "online" -> rows.values().stream().filter(r -> Boolean.TRUE.equals(r.get("online"))).toList();
                default -> throw new NetException("invalid", "only is customers, waiting or online");
            };
            return one(DeviceTables.page(List.copyOf(chosen), page));
        });
    }

    private Map<String, Object> away(NetworkService service, NetEngine engine, IComputerAccess computer, DeviceId id) {
        var table = new LinkedHashMap<String, Object>();
        table.put("deviceId", id.toString());
        table.put("kind", "away");
        table.put("online", false);
        table.put("attached", false);
        facts(service, engine, computer, id, table);
        return table;
    }

    /** {@code device(idOrAddress)}: the record, the state and what is known of the device. */
    @LuaFunction(mainThread = true)
    public final Object[] device(IComputerAccess computer, String idOrAddress) throws LuaException {
        return reply((service, engine) -> {
            var id = find(engine, idOrAddress);
            if (!itself(engine, computer, id)) requireHomeRead(engine, computer);
            var row = rows(service, engine, computer, id).get(id);
            if (row == null) {
                requireHouse(engine, computer, id);
                if (engine.router(pos).record(id) == null) {
                    throw new NetException("not_found", "the router knows no such device");
                }
                row = away(service, engine, computer, id);
            }
            return one(row);
        });
    }

    // ---- changing ----

    private record Request(CustomerBook.Options options, String id) {
    }

    private static Request options(Optional<Map<?, ?>> given) throws LuaException {
        Map<?, ?> table = given.orElse(Map.of());
        fields(table, Set.of("requestId", "revision"));
        var id = table.containsKey("requestId") ? CustomerBook.checkRequestId(text(table, "requestId")) : null;
        return new Request(new CustomerBook.Options(id, amount(table, "revision", -1)), id);
    }

    private static CustomerBook.Change change(Map<?, ?> table) throws LuaException {
        fields(table, Set.of("name", "address", "blocked", "approved", "down", "up", "bytes", "ends", "allow",
                "service", "addBytes", "addSeconds"));
        var change = new CustomerBook.Change();
        if (table.containsKey("name")) change.name(text(table, "name"));
        if (table.containsKey("address")) {
            var value = table.get("address");
            var address = Boolean.FALSE.equals(value) ? "" : text(table, "address");
            change.address(address.isEmpty() ? null : Ip4.parse(address));
        }
        if (table.containsKey("blocked")) change.blocked(bool(table, "blocked", false));
        if (table.containsKey("approved")) change.approved(bool(table, "approved", false));
        if (table.containsKey("down")) change.down(limit(table, "down", 0));
        if (table.containsKey("up")) change.up(limit(table, "up", 0));
        if (table.containsKey("bytes")) change.bytes(limit(table, "bytes", -1));
        if (table.containsKey("ends")) change.ends(limit(table, "ends", 0));
        if (table.containsKey("allow")) {
            var kinds = java.util.EnumSet.noneOf(CustomerBook.Kind.class);
            for (var word : strings(table.get("allow"), "allow")) {
                kinds.add(switch (word) {
                    case "data" -> CustomerBook.Kind.DATA;
                    case "voice" -> CustomerBook.Kind.VOICE;
                    case "text" -> CustomerBook.Kind.TEXT;
                    default -> throw new NetException("invalid", "allow lists data, voice and text");
                });
            }
            change.allow(kinds);
        }
        if (table.containsKey("service")) {
            if (bool(table, "service", true)) {
                throw new NetException("invalid", "service = false takes service away; set its fields to give it");
            }
            change.noService();
        }
        if (table.containsKey("addBytes")) change.addBytes(amount(table, "addBytes", 0));
        if (table.containsKey("addSeconds")) change.addSeconds(amount(table, "addSeconds", 0));
        return change;
    }

    /**
     * {@code setDevice(deviceId, changes|false [, {requestId=, revision=}])}: only named fields change, all of them
     * or none; {@code false} forgets the record. The device need not be there.
     */
    @LuaFunction(mainThread = true)
    public final Object[] setDevice(IComputerAccess computer, IArguments args) throws LuaException {
        var deviceId = args.getString(0);
        var value = args.get(1);
        var request = options(args.optTable(2));
        if (Boolean.FALSE.equals(value)) return forget(computer, deviceId, request);
        var table = table(value, "changes");
        var change = change(table);
        boolean serves = table.keySet().stream().anyMatch(SERVICE::contains);
        boolean names = table.containsKey("name") || table.containsKey("address") || table.containsKey("approved");
        boolean blocks = table.containsKey("blocked");
        return reply((service, engine) -> {
            var id = DeviceId.parse(deviceId);
            if (serves) requireService(engine, computer);
            if (names || !serves && !blocks) requireHome(engine, computer);
            if (blocks && !mayServe(engine, computer)) requireHome(engine, computer);
            if ((names || blocks) && homeOnly(engine, computer)) requireHouse(engine, computer, id);
            spend(service, engine, computer, request.id());
            var result = engine.router(pos).change(id, change, request.options());
            var out = recordTable(result.record());
            if (request.id() == null) return one(out);
            out.put("requestId", request.id());
            out.put("repeated", result.repeated());
            return onDisk(service, request.id(), result.repeated(), out);
        });
    }

    private Object[] forget(IComputerAccess computer, String deviceId, Request request) throws LuaException {
        if (request.id() != null) throw new NetException("invalid", "forgetting a record takes no requestId");
        return reply((service, engine) -> {
            var id = DeviceId.parse(deviceId);
            var router = engine.router(pos);
            var record = router.record(id);
            // Service needs its right, a name or a reservation the settings; a block alone either.
            if (record != null && record.service()) requireService(engine, computer);
            if (record == null || !record.name().isEmpty() || record.address() != null
                    || !record.service() && !mayServe(engine, computer)) {
                requireHome(engine, computer);
            }
            if (homeOnly(engine, computer)) requireHouse(engine, computer, id);
            if (record == null) throw new NetException("not_found", "the router keeps nothing about that device");
            if (request.options().revision() != -1 && request.options().revision() != record.revision()) {
                throw new NetException("stale_revision", "the record has changed since you read it");
            }
            budget(engine, computer);
            router.forget(id);
            return one(recordTable(record));
        });
    }

    /** {@code receipt(requestId)}: what a request did, or nil. */
    @LuaFunction
    public final Object[] receipt(IComputerAccess computer, String requestId) throws LuaException {
        return reply((service, engine) -> {
            if (!mayServe(engine, computer)) requireUnlocked(engine, computer);
            var receipt = engine.router(pos).receipt(CustomerBook.checkRequestId(requestId));
            if (receipt == null) return one(null);
            Map<String, Object> out;
            if (receipt.subject().startsWith("device:")) {
                out = recordTable(CustomerBook.record(receipt));
            } else {
                out = new LinkedHashMap<>();
                out.put("neighbour", receipt.subject().substring(receipt.subject().indexOf(':') + 1));
                var kept = receipt.result();
                out.put("name", kept.getString("name"));
                RouterNetwork.limits(out, kept.getLong("rate"), kept.getLong("bytes"), kept.getLong("ends"));
            }
            out.put("requestId", receipt.requestId());
            out.put("at", receipt.at());
            return one(out);
        });
    }
}
