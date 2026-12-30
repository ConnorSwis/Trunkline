package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.router.Suggestions;
import dev.trunkline.core.router.Transit;
import dev.trunkline.core.security.ComputerRights;
import dev.trunkline.mod.block.Accent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.device.CableGuard;
import dev.trunkline.mod.device.DeviceNames;
import dev.trunkline.mod.gui.screen.RouterChanges;
import dev.trunkline.mod.net.LineStatus;
import dev.trunkline.mod.net.Managed;
import dev.trunkline.mod.net.NetworkService;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The router: its facts and settings here, devices and customers in
 * {@link RouterDevices}, ports, rules, routes and neighbours in {@link RouterNetwork}. Ports are named after the side of
 * the block: down, up, north, south, west, east.
 */
final class RouterPeripheral extends RouterNetwork {
    private static final Set<String> SETTINGS = Set.of("name", "accent", "password", "ownerOnly", "role", "wan",
            "provider", "managed", "homePassword", "approval", "suggestions");

    RouterPeripheral(DeviceBlockEntity entity) {
        super(entity);
    }

    @Override
    void control(NetEngine engine, Map<String, Object> out) {
        out.put("managed", engine.managed(pos));
        out.put("homePassword", engine.homePasswordStamp(pos) != null);
    }

    // ---- facts and settings ----

    /** Everything about the router which this computer may see, in one table. */
    @LuaFunction(mainThread = true)
    public final Object[] info(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            var out = new LinkedHashMap<String, Object>();
            out.put("type", getType());
            out.put("deviceId", deviceId(service, engine));
            out.put("unlocked", engine.isUnlocked(computer.getID(), pos));
            status(service, engine, out);
            var accent = entity().accent();
            if (accent >= 0) out.put("accent", accent);
            if (mayHomeLook(engine, computer)) {
                out.put("name", DeviceNames.of(entity()));
                out.putAll(controlFacts(service, engine));
                out.put("tier", word(engine.router(pos).tier()));
            }
            if (mayHomeRead(engine, computer)) {
                hardware(service, engine, computer, out);
                out.put("approval", engine.approval(pos));
                out.put("counters", counters(service, engine));
            } else if (mayHomeLook(engine, computer)) {
                out.put("warnings", warnings(service, engine));
            }
            if (mayRead(engine, computer)) {
                var s = engine.locked(() -> engine.suggestions().of(engine.router(pos).deviceId()));
                var suggestions = new LinkedHashMap<String, Object>();
                if (!s.home().isEmpty()) suggestions.put("home", s.home());
                if (!s.search().isEmpty()) suggestions.put("search", s.search());
                if (!s.directory().isEmpty()) suggestions.put("directory", s.directory());
                out.put("suggestions", suggestions);
            }
            return one(out);
        });
    }

    /** Role, limits, the provider's side, the connection to it and what is wrong on the cables. */
    private void hardware(NetworkService service, NetEngine engine, IComputerAccess computer,
            Map<String, Object> out) {
        engine.locked(() -> {
            var router = engine.router(pos);
            var tier = router.tier();
            var limits = new LinkedHashMap<String, Object>();
            limits.put("copperKiB", tier.copperKiB);
            limits.put("fiberKiB", tier.fiberKiB);
            limits.put("forwardKiB", tier.forwardKiB);
            limits.put("natEntries", tier.natEntries);
            limits.put("forwards", tier.forwards);
            limits.put("peers", tier.peers);
            limits.put("peerRoutes", tier.peerRoutes);
            out.put("role", word(router.role()));
            out.put("tier", word(tier));
            out.put("limits", limits);
            var wan = router.wan();
            var node = engine.node(pos);
            var chosen = node == null ? "" : node.attribute(DeviceSettings.WAN);
            out.put("wan", chosen.matches("[0-5]") ? side(Integer.parseInt(chosen)) : "auto");
            var nat = new LinkedHashMap<String, Object>();
            nat.put("state", wan.state());
            if (wan.address() != null) nat.put("wan", wan.address().toString());
            if (wan.port() >= 0) nat.put("side", side(wan.port()));
            nat.put("mappings", router.natSize());
            nat.put("limit", router.natLimit());
            out.put("nat", nat);
            var asn = node == null || homeOnly(engine, computer) ? "" : node.attribute(DeviceSettings.ASN);
            if (asn.matches("[0-9]{1,10}")) {
                out.put("provider", Long.parseLong(asn));
                var provider = engine.registry().providers().byAsn(Long.parseLong(asn));
                if (provider != null && provider.player().equals(node.attribute(DeviceSettings.OWNER))) {
                    out.put("providerName", provider.name());
                }
            }
            return null;
        });
        out.put("uplink", uplink(service, engine));
        out.put("warnings", warnings(service, engine));
    }

    /** What is wrong on the cables, which the screen tells everybody. */
    private Map<String, Object> warnings(NetworkService service, NetEngine engine) {
        var warnings = new LinkedHashMap<String, Object>();
        var taken = engine.providerTaken(pos);
        if (taken != null) {
            var provider = new LinkedHashMap<String, Object>();
            provider.put("side", side(taken.side()));
            var owner = taken.owner().isEmpty() ? "" : CableGuard.name(service.server(), taken.owner());
            if (!owner.isEmpty()) provider.put("owner", owner);
            warnings.put("provider", provider);
        }
        var second = engine.secondAddressGiver(pos);
        if (second != null) {
            var addresses = new LinkedHashMap<String, Object>();
            addresses.put("side", side(second.side()));
            // Where it stands and what it is called, for one's own router only.
            if (second.sameOwner()) {
                if (!second.name().isEmpty()) addresses.put("name", second.name());
                addresses.put("x", second.other().x());
                addresses.put("y", second.other().y());
                addresses.put("z", second.other().z());
            }
            warnings.put("addresses", addresses);
        }
        return warnings;
    }

    /** How this router's own connection to a provider is doing. */
    private Map<String, Object> uplink(NetworkService service, NetEngine engine) {
        var status = LineStatus.read(engine, pos);
        var out = new LinkedHashMap<String, Object>();
        out.put("state", status.state().word());
        if (!status.name().isEmpty()) out.put("name", status.name());
        if (!status.address().isEmpty()) out.put("address", status.address());
        if (status.state() == LineStatus.State.ACTIVE) {
            limits(out, 0, status.remaining(), status.until());
            out.put("down", status.downRate() == 0 ? (Object) false : status.downRate());
            out.put("up", status.upRate() == 0 ? (Object) false : status.upRate());
        }
        if (!status.provider().isEmpty()) out.put("provider", status.provider());
        var whose = LineStatus.providerOwner(engine, status.line());
        var player = whose.isEmpty() ? "" : CableGuard.name(service.server(), whose);
        if (!player.isEmpty()) out.put("providerOwner", player);
        return out;
    }

    /** {@code set(changes)}: the settings by the names {@code info} gives them; all of them or none. */
    @LuaFunction(mainThread = true)
    public final Object[] set(IComputerAccess computer, IArguments args) throws LuaException {
        Map<?, ?> table = args.getTable(0);
        fields(table, SETTINGS);
        var name = table.containsKey("name") ? text(table, "name") : null;
        var password = table.containsKey("password") ? text(table, "password") : null;
        var homePassword = table.containsKey("homePassword") ? text(table, "homePassword") : null;
        var role = table.containsKey("role") ? text(table, "role") : null;
        var wanSide = table.containsKey("wan") ? text(table, "wan") : null;
        Map<?, ?> suggested = table.containsKey("suggestions")
                ? table(table.get("suggestions"), "suggestions") : null;
        if (suggested != null) fields(suggested, Set.of("home", "search", "directory"));
        var suggestion = suggested == null ? null : new Suggestions.Suggestion(
                suggested.containsKey("home") ? text(suggested, "home") : "",
                suggested.containsKey("search") ? text(suggested, "search") : "",
                suggested.containsKey("directory") ? text(suggested, "directory") : "");
        return reply((service, engine) -> {
            var keep = table.containsKey("ownerOnly") ? Boolean.valueOf(bool(table, "ownerOnly", false)) : null;
            var managed = table.containsKey("managed") ? Boolean.valueOf(bool(table, "managed", false)) : null;
            var approval = table.containsKey("approval") ? Boolean.valueOf(bool(table, "approval", false)) : null;
            boolean settings = name != null || table.containsKey("accent") || password != null || keep != null
                    || role != null || wanSide != null || table.containsKey("provider") || suggestion != null;
            // As on the screen, which asks for the owner: the password alone does not do for managing.
            if (managed != null) requireRight(engine, computer, ComputerRights.SETTINGS);
            if (settings) requireUnlocked(engine, computer);
            if (homePassword != null || approval != null || table.isEmpty()) requireHome(engine, computer);
            boolean home = homeOnly(engine, computer);
            if (password != null || keep != null) checkControl(engine, computer, password, keep);
            var checkedName = name == null ? null : dev.trunkline.core.router.RouterState.checkName(name);
            if (role != null && !Set.of("home", "routed", "access", "border").contains(role)) {
                throw new NetException("invalid", "the role is home, routed, access or border");
            }
            var changes = new HashMap<String, String>();
            if (role != null) changes.put(DeviceSettings.ROLE, role);
            if (wanSide != null) {
                changes.put(DeviceSettings.WAN, wanSide.equals("auto") ? wanSide : Integer.toString(port(wanSide)));
            }
            var accent = table.get("accent");
            int rgb = Accent.NONE;
            if (accent instanceof Double d && d == Math.rint(d) && d >= 0 && d <= 0xFFFFFF) rgb = d.intValue();
            else if (accent != null && !Boolean.FALSE.equals(accent)) {
                throw new NetException("invalid", "a colour is 0x000000 to 0xFFFFFF, or false for none");
            }
            var value = table.get("provider");
            Long asn = null;
            if (value instanceof Double d && d == Math.rint(d) && d > 0 && d < 1L << 32) asn = d.longValue();
            else if (value instanceof String s && s.matches("[0-9]{1,10}")) asn = Long.parseLong(s);
            else if (value != null && !Boolean.FALSE.equals(value)) {
                throw new NetException("invalid", "give a provider number, or false");
            }
            if (homePassword != null && homePassword.getBytes(StandardCharsets.UTF_8).length > 128) {
                throw new NetException("invalid", "a password is at most 128 bytes");
            }
            if (entity().isRemoved()) throw new NetException("not_found", "the block is gone");
            budget(engine, computer);
            // What may still be refused comes first: managing, and a provider which is not the owner's.
            if (managed != null) Managed.set(service, pos, managed, homePassword == null ? "" : homePassword);
            if (table.containsKey("provider")) service.setProvider(pos, asn);
            if (homePassword != null && managed == null) {
                Managed.setHomePassword(service, pos, homePassword, !home);
            }
            if (approval != null) engine.setApproval(pos, approval);
            if (checkedName != null) DeviceNames.set(entity(), checkedName);
            if (table.containsKey("accent")) entity().setAccent(rgb);
            if (!changes.isEmpty()) service.changeSettings(pos, changes);
            if (suggestion != null) {
                engine.locked(() -> {
                    engine.suggestions().set(engine.router(pos).deviceId(), suggestion);
                    return null;
                });
            }
            if (password != null || keep != null) applyControl(service, engine, computer, password, keep);
            return one(true);
        });
    }

    // ---- why something does not work ----

    /** {@code diagnose()}: checks of the router; {@code diagnose(deviceId)}: why a device does or does not get through. */
    @LuaFunction(mainThread = true)
    public final Object[] diagnose(IComputerAccess computer, IArguments args) throws LuaException {
        var deviceId = args.optString(0, null);
        return reply((service, engine) -> {
            if (deviceId == null) {
                requireLook(engine, computer);
                return one(diagnosis(service, engine));
            }
            if (!mayServe(engine, computer)) requireUnlocked(engine, computer);
            var device = DeviceId.parse(deviceId);
            return one(engine.locked(() -> {
                var router = engine.router(pos);
                switch (router.status(device)) {
                    case BLOCKED:
                        return verdict("blocked", "This device is blocked here.");
                    case WAITING:
                        return verdict("not_approved", "This device is waiting for approval.");
                    case ENDED:
                        return verdict("restricted", "The service has ended.");
                    case USED_UP:
                        return verdict("restricted", "The data is used up.");
                    case CLOSED:
                        return verdict("restricted", "This device has no service, and devices without one reach the"
                                + " sign-in page only.");
                    default:
                }
                var bought = engine.transit().bought(router.deviceId()).stream().filter(a -> a.accepted()).toList();
                if (!bought.isEmpty() && bought.stream().noneMatch(a -> a.state() == Transit.State.ACTIVE)) {
                    return verdict("no_transit", "The network's own connection has ended or is used up.");
                }
                return verdict("", "Nothing here stops this device.");
            }));
        });
    }

    private static Map<String, Object> verdict(String code, String message) {
        return Map.of("ok", code.isEmpty(), "code", code, "message", message);
    }

    // ---- rights ----

    /** Asks the owner, on the router's screen, for rights: {@code {"lines", "routes", "settings"}}. */
    @LuaFunction
    public final Object[] requestAccess(IComputerAccess computer, IArguments args) throws LuaException {
        var label = args.getString(0);
        var wanted = new HashSet<>(strings(args.getTable(1), "rights"));
        return reply((service, engine) -> {
            engine.locked(() -> {
                engine.rights().request(router(engine), computer.getID(), label, wanted);
                return null;
            });
            service.settingsChanged();
            return one(true);
        });
    }

    /**
     * {@code {rights, requested, computers?}}: what this computer may do and is asking for; with the router unlocked,
     * also which computers hold rights and which ask. Giving rights is done at the screen.
     */
    @LuaFunction
    public final Object[] access(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> one(engine.locked(() -> {
            var id = router(engine);
            var out = new LinkedHashMap<String, Object>();
            out.put("rights", engine.rights().of(id, computer.getID()).stream().sorted().toList());
            out.put("requested", engine.rights().requests(id).stream().filter(e -> e.computer() == computer.getID())
                    .flatMap(e -> e.rights().stream()).sorted().toList());
            if (mayManage(engine, computer)) {
                var computers = new LinkedHashMap<Integer, Map<String, Object>>();
                for (var e : engine.rights().entries(id)) {
                    computers.put(e.computer(), computerRow(e.computer(), e.label()));
                }
                for (var e : engine.rights().requests(id)) {
                    computers.computeIfAbsent(e.computer(), k -> computerRow(k, e.label()))
                            .put("requested", e.rights().stream().sorted().toList());
                }
                for (var e : engine.rights().entries(id)) {
                    computers.get(e.computer()).put("rights", e.rights().stream().sorted().toList());
                }
                out.put("computers", new ArrayList<>(computers.values()));
            }
            return out;
        })));
    }

    private static Map<String, Object> computerRow(int computer, String label) {
        var out = new LinkedHashMap<String, Object>();
        out.put("computer", computer);
        out.put("label", label);
        out.put("rights", List.of());
        out.put("requested", List.of());
        return out;
    }

    /** Takes a computer's rights and request away. */
    @LuaFunction(mainThread = true)
    public final Object[] removeAccess(IComputerAccess computer, int other) throws LuaException {
        return reply((service, engine) -> {
            requireUnlocked(engine, computer);
            var known = engine.locked(() -> {
                var id = router(engine);
                return !engine.rights().of(id, other).isEmpty()
                        || engine.rights().requests(id).stream().anyMatch(e -> e.computer() == other);
            });
            if (!known) throw new NetException("not_found", "that computer has no rights and asks for none");
            budget(engine, computer);
            RouterChanges.removeComputer(service, pos, other);
            return one(true);
        });
    }

    // ---- events ----

    /**
     * Port up and down, load, warnings and learned routes come as {@code trunkline_link_alert}; everything about
     * devices and neighbours is {@code trunkline_device} (see {@link DeviceWatch}).
     */
    @Override
    List<AutoCloseable> listen(NetEngine engine) {
        return List.of(
                engine.observeLines(notice -> {
                    if (!notice.router().equals(engine.deviceId(pos))) return;
                    switch (notice.kind()) {
                        case "link" -> events.send(engine, pos, "trunkline_link_alert",
                                side(Integer.parseInt(notice.subject())), notice.detail());
                        case "route" -> events.send(engine, pos, "trunkline_link_alert", notice.subject(), "routes");
                        default -> {
                        }
                    }
                }),
                engine.observeDevices(notice -> {
                    // Warnings about the cables; what happens to devices is DeviceWatch's.
                    if (!notice.router().equals(engine.deviceId(pos))
                            || Set.of("config", "client_joined", "client_left", "service", "ended", "used_up")
                                    .contains(notice.what())) {
                        return;
                    }
                    var subject = notice.client() == null ? notice.router() : notice.client();
                    events.send(engine, pos, "trunkline_link_alert", subject.toString(), notice.what());
                }),
                engine.linkStats().observe(alert -> {
                    var key = alert.subject();
                    var id = engine.deviceId(pos);
                    if (id == null || !key.id().equals(id.toString())) return;
                    var subject = switch (key.kind()) {
                        case PORT -> key.peer().length() == 1 ? side(Integer.parseInt(key.peer())) : null;
                        case TRANSIT -> key.peer();
                        default -> null;
                    };
                    if (subject != null) {
                        events.send(engine, pos, "trunkline_link_alert", subject, word(alert.kind()));
                    }
                }));
    }
}
