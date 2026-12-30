package dev.trunkline.mod.peripheral;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.BlockList;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.service.CustomerBook;
import dev.trunkline.mod.gui.screen.DeviceRow;
import dev.trunkline.mod.gui.screen.SwitchScreen;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The event {@code trunkline_device}: once a second, what a watched device shows is compared with a second ago,
 * so screens, programs and the world are all noticed the same way. Only devices with a computer beside them
 * which may hear are looked at. A device and action comes at most once a second, and more than
 * {@link #MAX_EVENTS} changes are summed up in one event "many". What comes and goes between two looks is not
 * seen. The looks of many watched devices are spread over the ticks of the second. Server thread only, except
 * where noted.
 */
public final class DeviceWatch {
    private static final int PERIOD = 20;
    static final int MAX_EVENTS = 16;
    /** First looks at most in one tick: after a start every watched device wants one at once. */
    private static final int FIRST_LOOKS = 8;
    /** Hands the watched devices out over the ticks of a period. */
    private static int phases;

    /** Added and removed on any thread. */
    private static final Set<DevicePeripheral> WATCHED = ConcurrentHashMap.newKeySet();
    private static final Map<NodePos, Actor> ACTORS = new ConcurrentHashMap<>();

    private record Actor(Object who, long tick) {
    }

    /** What the last look saw. */
    static final class State {
        private NetEngine engine;
        private long next;
        private Snapshot seen;
        private int phase = -1;
        private int looks;
    }

    private record Snapshot(Map<DeviceId, Map<String, Object>> present, Set<DeviceId> blocked,
            Map<DeviceId, String> names, Map<DeviceId, Ip4> reserved, boolean approval, Set<DeviceId> approved,
            Set<DeviceId> waiting, Map<Integer, List<String>> requests, String name, boolean keep, boolean managed,
            Object password, int wan, Map<DeviceId, CustomerBook.Record> records,
            Map<DeviceId, CustomerBook.State> states, Map<DeviceId, String> neighbours) {
    }

    private record Change(String action, DeviceId device, Map<String, Object> table, boolean home) {
    }

    private DeviceWatch() {
    }

    static void watch(DevicePeripheral device) {
        WATCHED.add(device);
    }

    static void unwatch(DevicePeripheral device) {
        WATCHED.remove(device);
    }

    /** How often the device here has been looked at since a computer came beside it; -1 if it is not watched. */
    public static int looks(NodePos pos) {
        for (var device : WATCHED) {
            if (device.pos.equals(pos)) return device.watched.looks;
        }
        return -1;
    }

    /** One look and comparison, as a second's check does them, for measuring; answers the devices seen. */
    public static int measure(NetworkService service, NodePos pos) {
        var seen = look(service, pos);
        compare(service, pos, seen, look(service, pos));
        return seen.present.size();
    }

    /** A screen ({@code "player"}) or a computer (its id) has just changed the device here. From any thread. */
    public static void changedBy(NodePos pos, Object who) {
        var service = NetworkService.current();
        if (service == null || service.engine() == null) return;
        ACTORS.put(pos, new Actor(who, service.engine().now()));
    }

    public static void tick(NetworkService service) {
        var engine = service.engine();
        long now = engine.now();
        int first = 0;
        for (var device : WATCHED) {
            var state = device.watched;
            if (state.engine != engine) {
                state.engine = engine;
                state.seen = null;
                state.next = 0;
            }
            if (now < state.next) continue;
            var listeners = device.events.listeners(engine, device.pos);
            if (listeners.isEmpty() || engine.node(device.pos) == null) {
                state.seen = null;
                // Somebody who unlocks now is looked after almost at once.
                state.next = now + PERIOD / 4;
                continue;
            }
            if (state.seen == null && first++ >= FIRST_LOOKS) continue;
            if (state.phase < 0) state.phase = Math.floorMod(phases++, PERIOD);
            state.looks++;
            var next = look(service, device.pos);
            var actor = ACTORS.get(device.pos);
            var who = actor != null && now - actor.tick <= 2 * PERIOD ? actor.who : null;
            var changes = state.seen == null ? List.<Change>of() : compare(service, device.pos, state.seen, next);
            state.seen = next;
            // The device's own tick of the period, at most a period from now.
            state.next = now + PERIOD - Math.floorMod(now - state.phase, PERIOD);
            if (changes.isEmpty()) continue;
            listeners.forEach((computer, full) -> {
                var mine = changes.stream().filter(c -> full || c.home).toList();
                int shown = mine.size() > MAX_EVENTS ? MAX_EVENTS - 1 : mine.size();
                for (var change : mine.subList(0, shown)) {
                    var table = new LinkedHashMap<>(change.table);
                    if (who != null && !change.action.equals("joined") && !change.action.equals("left")) {
                        table.put("by", who);
                    }
                    DeviceEvents.queueEvent(computer, "trunkline_device", table);
                }
                if (mine.size() > shown) {
                    DeviceEvents.queueEvent(computer, "trunkline_device",
                            Map.of("action", "many", "count", mine.size() - shown));
                }
            });
        }
    }

    private static String word(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static Map<String, Object> facts(DeviceRow row, int side) {
        var out = new LinkedHashMap<String, Object>();
        out.put("deviceId", row.id());
        out.put("kind", word(row.kind()));
        if (side >= 0) out.put("side", word(Face.values()[side]));
        if (!row.address().isEmpty()) out.put("address", row.address());
        if (!row.name().isEmpty()) out.put("name", row.name());
        if (!row.label().isEmpty()) out.put("label", row.label());
        if (row.computer() >= 0) out.put("computer", row.computer());
        return out;
    }

    private static Snapshot look(NetworkService service, NodePos pos) {
        var engine = service.engine();
        var node = engine.node(pos);
        var present = new LinkedHashMap<DeviceId, Map<String, Object>>();
        var blocked = new HashSet<DeviceId>();
        var names = new HashMap<DeviceId, String>();
        var reserved = new HashMap<DeviceId, Ip4>();
        var requests = new HashMap<Integer, List<String>>();
        var approved = new HashSet<DeviceId>();
        var waiting = new HashSet<DeviceId>();
        var records = new HashMap<DeviceId, CustomerBook.Record>();
        var states = new HashMap<DeviceId, CustomerBook.State>();
        var neighbours = new HashMap<DeviceId, String>();
        int wan = -1;
        boolean approval = false;
        if (node.kind() == NodeKind.ROUTER || node.kind() == NodeKind.SWITCH) {
            approval = engine.approval(pos);
            approved.addAll(engine.approved(pos));
            engine.waiting(pos).forEach(w -> waiting.add(w.id()));
        }
        if (node.kind() == NodeKind.ROUTER) {
            var router = engine.router(pos);
            wan = router.wan().port();
            engine.locked(() -> {
                for (var record : router.records()) {
                    var device = record.device();
                    records.put(device, record);
                    if (!record.name().isEmpty()) names.put(device, record.name());
                    if (record.address() != null) reserved.put(device, record.address());
                    if (record.service()) states.put(device, router.status(device));
                }
                blocked.addAll(router.barred());
                var me = router.deviceId();
                for (var sold : engine.transit().sold(me)) neighbours.put(sold.buyer(), sold.state().name());
                for (var bought : engine.transit().bought(me)) neighbours.put(bought.seller(), bought.state().name());
                return null;
            });
            var leased = new HashSet<DeviceId>();
            router.leases().forEach(l -> leased.add(l.lease().client()));
            for (var d : router.devices()) {
                // A computer which is off stays for as long as it holds an address.
                if (!d.attached() || !(d.running() || leased.contains(d.id()) || engine.staticInterface(d.id()))) {
                    continue;
                }
                var row = SwitchScreen.row(service, d, names.getOrDefault(d.id(), ""), "", false, at -> "");
                present.put(d.id(), facts(row, d.port()));
            }
            var id = router.deviceId();
            if (router.role() == RouterRole.ACCESS) {
                // Customers' own routers are not computers on the network: they are its lines.
                engine.locked(() -> {
                    for (var session : engine.lines().sessions(id)) {
                        if (!session.kind().equals("home")) continue;
                        var customer = session.customer();
                        var table = new LinkedHashMap<String, Object>();
                        table.put("deviceId", customer.toString());
                        table.put("kind", "house");
                        table.put("address", session.address().toString());
                        if (session.port() >= 0) table.put("side", word(Face.values()[session.port()]));
                        var name = names.get(customer);
                        if (name != null) table.put("name", name);
                        present.put(customer, table);
                    }
                    return null;
                });
            }
            engine.locked(() -> {
                for (var entry : engine.rights().requests(id)) {
                    requests.put(entry.computer(), entry.rights().stream().sorted().toList());
                }
                return null;
            });
        } else if (node.kind() == NodeKind.SWITCH) {
            var segment = engine.segmentOf(pos);
            for (var d : segment.devices()) {
                if (!(d.running() || d.address() != null)) continue;
                var row = SwitchScreen.row(service, d, segment.names().getOrDefault(d.id(), ""), "", false, at -> "");
                present.put(d.id(), facts(row, -1));
            }
            names.putAll(DeviceLabels.read(engine, pos));
        } else if (node.kind() == NodeKind.ACCESS_POINT || node.kind() == NodeKind.TOWER) {
            var segment = engine.segmentOf(pos);
            for (var client : engine.clients(pos)) {
                var table = new LinkedHashMap<String, Object>();
                table.put("deviceId", client.device().toString());
                table.put("kind", "wireless");
                if (client.hostId() < dev.trunkline.core.phone.Phones.HANDHELD_HOSTS) {
                    table.put("computer", client.hostId());
                }
                var name = segment.names().getOrDefault(client.device(), "");
                if (!name.isEmpty()) table.put("name", name);
                present.put(client.device(), table);
            }
            blocked.addAll(BlockList.parse(node.attribute(BlockList.ATTRIBUTE)).keySet());
            names.putAll(DeviceLabels.read(engine, pos));
        }
        var own = dev.trunkline.mod.device.DeviceNames.of(service, pos);
        return new Snapshot(present, blocked, names, reserved, approval, approved, waiting, requests, own,
                engine.removalProtected(pos), engine.managed(pos), engine.devicePasswordStamp(pos), wan, records, states,
                neighbours);
    }

    private static List<Change> compare(NetworkService service, NodePos pos, Snapshot was, Snapshot now) {
        var out = new ArrayList<Change>();
        for (var id : now.present.keySet()) {
            if (!was.present.containsKey(id)) out.add(device("joined", id, was, now));
        }
        for (var id : was.present.keySet()) {
            if (!now.present.containsKey(id)) out.add(device("left", id, was, now));
        }
        for (var id : now.blocked) if (!was.blocked.contains(id)) out.add(device("blocked", id, was, now));
        for (var id : was.blocked) if (!now.blocked.contains(id)) out.add(device("restored", id, was, now));
        var named = new HashSet<>(was.names.keySet());
        named.addAll(now.names.keySet());
        for (var id : named) {
            if (!Objects.equals(was.names.get(id), now.names.get(id))) out.add(device("named", id, was, now));
        }
        var reserved = new HashSet<>(was.reserved.keySet());
        reserved.addAll(now.reserved.keySet());
        for (var id : reserved) {
            var address = now.reserved.get(id);
            if (Objects.equals(was.reserved.get(id), address)) continue;
            var change = device("reserved", id, was, now);
            change.table.remove("address");
            if (address != null) change.table.put("address", address.toString());
            out.add(change);
        }
        // Switching approval on or off lets in or forgets everything at once: that is not news about each device.
        if (was.approval && now.approval) {
            for (var id : now.approved) if (!was.approved.contains(id)) out.add(device("approved", id, was, now));
            for (var id : was.approved) if (!now.approved.contains(id)) out.add(device("refused", id, was, now));
            for (var id : was.waiting) {
                if (!now.waiting.contains(id) && !now.approved.contains(id) && !was.approved.contains(id)
                        && now.present.containsKey(id)) {
                    out.add(device("refused", id, was, now));
                }
            }
        }
        now.records.forEach((id, record) -> {
            var before = was.records.get(id);
            boolean served = record.service() || before != null && before.service();
            if (served && (before == null || before.revision() != record.revision())) {
                out.add(device("service", id, was, now));
            }
        });
        was.records.forEach((id, before) -> {
            if (before.service() && !now.records.containsKey(id)) out.add(device("service", id, was, now));
        });
        now.states.forEach((id, state) -> {
            if (state != was.states.get(id)
                    && (state == CustomerBook.State.ENDED || state == CustomerBook.State.USED_UP)) {
                out.add(device(state.word(), id, was, now));
            }
        });
        for (var id : now.waiting) if (!was.waiting.contains(id)) out.add(device("waiting", id, was, now));
        var neighbours = new HashSet<>(was.neighbours.keySet());
        neighbours.addAll(now.neighbours.keySet());
        for (var id : neighbours) {
            var state = now.neighbours.get(id);
            if (Objects.equals(was.neighbours.get(id), state)) continue;
            var change = device("neighbour", id, was, now);
            change.table.put("state", state == null ? "removed" : state.toLowerCase(Locale.ROOT));
            out.add(change);
        }
        now.requests.forEach((computer, rights) -> {
            if (rights.equals(was.requests.get(computer))) return;
            var table = own("requested", service, pos);
            table.put("computer", computer);
            table.put("rights", rights);
            out.add(new Change("requested", null, table, false));
        });
        if (was.keep != now.keep || was.managed != now.managed) {
            var table = own("protection", service, pos);
            table.put("ownerOnly", now.keep);
            table.put("managed", now.managed);
            out.add(new Change("protection", null, table, false));
        }
        if (was.password != now.password) {
            var table = own("password", service, pos);
            table.put("password", now.password != null);
            out.add(new Change("password", null, table, false));
        }
        if (!was.name.equals(now.name)) {
            var table = own("named", service, pos);
            if (!now.name.isEmpty()) table.put("name", now.name);
            out.add(new Change("named", null, table, false));
        }
        return out;
    }

    /** A change of the watched device itself. */
    private static Map<String, Object> own(String action, NetworkService service, NodePos pos) {
        var out = new LinkedHashMap<String, Object>();
        out.put("action", action);
        out.put("deviceId", String.valueOf(service.engine().deviceId(pos)));
        return out;
    }

    /** A change about a device on the network; {@code home} unless it is on a managed router's internet side. */
    private static Change device(String action, DeviceId id, Snapshot was, Snapshot now) {
        var facts = now.present.containsKey(id) ? now.present.get(id) : was.present.get(id);
        var table = new LinkedHashMap<String, Object>();
        table.put("action", action);
        table.put("deviceId", id.toString());
        if (facts != null) table.putAll(facts);
        var name = now.names.get(id);
        if (name != null) table.put("name", name);
        var side = table.get("side");
        boolean home = now.wan < 0 || side == null || !side.equals(word(Face.values()[now.wan]));
        return new Change(action, id, table, home);
    }
}
