package dev.trunkline.mod.gui.screen;

import static dev.trunkline.mod.gui.screen.Screens.Result.done;
import static dev.trunkline.mod.gui.screen.Screens.Result.refused;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.router.Router;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.core.BlockPos;

/** The state and the actions of the switch screen, and what both screens say about devices. */
public final class SwitchScreen {
    private SwitchScreen() {
    }

    public static Attached attached(NodeKind kind) {
        return switch (kind) {
            case CABLE -> Attached.CABLE;
            case SWITCH -> Attached.SWITCH;
            case ROUTER -> Attached.ROUTER;
            case NIC -> Attached.COMPUTER;
            case ACCESS_POINT -> Attached.ACCESS_POINT;
            case TOWER, TOWER_MAST -> Attached.TOWER;
            case BACKBONE -> Attached.BACKBONE;
            case PHONE -> Attached.PHONE;
            case REGISTRY -> Attached.REGISTRY;
            case LOCKER -> Attached.LOCKER;
            case TAP -> Attached.TAP;
            case RELAY -> Attached.RELAY;
        };
    }

    /** A row of a list. {@code own} gives the device's own name if the reader may know it, "" otherwise. */
    public static DeviceRow row(NetworkService service, Router.Device device, String name, String reserved, boolean blocked,
            Function<NodePos, String> own) {
        var kind = !device.attached() ? DeviceRow.Kind.AWAY
                : device.wireless() ? DeviceRow.Kind.WIRELESS
                : device.node() == NodeKind.PHONE ? DeviceRow.Kind.PHONE
                : device.node() == NodeKind.REGISTRY ? DeviceRow.Kind.REGISTRY : DeviceRow.Kind.COMPUTER;
        var computer = device.attached() ? service.computers().get(device.hostId()) : null;
        var label = device.attached() ? own.apply(service.engine().blockOf(device.id())) : "";
        if (label.isEmpty()) label = computer == null || computer.getLabel() == null ? "" : computer.getLabel();
        label = label.replaceAll("[\\p{Cntrl}\u00A7]", "");
        if (label.length() > RouterState.MAX_NAME) label = label.substring(0, RouterState.MAX_NAME);
        return new DeviceRow(device.id().toString(), device.port(),
                device.address() == null ? "" : device.address().toString(), name, label, kind,
                device.attached() ? device.hostId() : -1, reserved, blocked, device.running(), device.attached(),
                device.rxBytes(), device.txBytes());
    }

    /** The devices the router or switch at {@code at} holds back, as screens and programs show them. */
    public static List<WaitingDevice> waiting(NetworkService service, NodePos at, Function<NodePos, String> own) {
        var engine = service.engine();
        long now = engine.now();
        var out = new ArrayList<WaitingDevice>();
        var list = engine.waiting(at);
        if (list.isEmpty()) return out;
        var node = engine.node(at);
        var router = node != null && node.kind() == NodeKind.ROUTER ? engine.router(at) : null;
        var sides = new java.util.HashMap<DeviceId, Integer>();
        if (router != null) {
            for (var device : router.devices()) {
                if (device.attached()) sides.put(device.id(), device.port());
            }
            for (var session : engine.locked(() -> engine.lines().sessions(router.deviceId()))) {
                if (session.kind().equals("home")) sides.put(session.customer(), session.port());
            }
        }
        var cells = dev.trunkline.mod.cell.CellService.current();
        for (var waiting : list) {
            var holder = cells == null ? null : cells.holder(waiting.id());
            boolean house = waiting.kind() == NodeKind.ROUTER
                    && engine.router(waiting.pos()).role() == dev.trunkline.core.router.RouterRole.HOME;
            var name = holder != null ? "" : nameOf(service, waiting.pos(), own);
            if (house) {
                var record = router == null ? null : router.record(waiting.id());
                var given = record == null ? "" : record.name();
                if (given != null && !given.isEmpty()) name = given;
                else if (name.isEmpty()) name = engine.router(waiting.pos()).name();
            }
            out.add(new WaitingDevice(waiting.id().toString(), name,
                    holder != null ? NodeKind.PHONE.name() : waiting.kind().name(),
                    Math.max(0, now - waiting.since()) / 20, house,
                    holder != null ? holder : ownerName(service, waiting.pos()),
                    sides.getOrDefault(waiting.id(), -1)));
        }
        return out;
    }

    /** The player name of whoever owns the device there, or empty. */
    static String ownerName(NetworkService service, NodePos pos) {
        var owner = dev.trunkline.mod.gui.Permissions.owner(service, pos);
        var cache = service.server().getProfileCache();
        return owner == null || cache == null ? "" : cache.get(owner).map(p -> p.getName()).orElse("");
    }

    /** The device's own name, else the label of its computer, else nothing. */
    private static String nameOf(NetworkService service, NodePos pos, Function<NodePos, String> own) {
        var node = service.engine().node(pos);
        var name = own.apply(pos);
        if (name.isEmpty() && node != null && node.kind() == NodeKind.NIC) {
            var bound = service.nics().bound(pos);
            var computer = bound == null ? null : service.computers().get(bound.computerId());
            if (computer != null && computer.getLabel() != null) name = computer.getLabel();
        }
        name = name.replaceAll("[\\p{Cntrl}\u00A7]", "");
        return name.length() > RouterState.MAX_NAME ? name.substring(0, RouterState.MAX_NAME) : name;
    }

    static Screens.Result approval(NetworkService service, NodePos pos, ScreenAction action) {
        var engine = service.engine();
        if (action instanceof ScreenAction.SetApproval set) {
            engine.setApproval(pos, set.on());
            return done(set.on() ? "approval_on" : "approval_off");
        }
        if (action instanceof ScreenAction.ApproveDevice approve) {
            engine.approve(pos, DeviceId.parse(approve.id()));
            return done("device_approved");
        }
        if (action instanceof ScreenAction.RefuseDevice refuse) {
            engine.refuse(pos, DeviceId.parse(refuse.id()));
            return done("device_refused");
        }
        return refused("invalid");
    }

    private static int revision(String name) {
        return name.hashCode() & 0x7FFFFFFF;
    }

    static SwitchView view(NetworkService service, BlockPos block, NodePos pos, boolean manage,
            Function<NodePos, String> own) {
        var engine = service.engine();
        var node = engine.node(pos);
        var name = node == null ? "" : node.attribute(DeviceSettings.NAME);
        var links = new ArrayList<SwitchView.Link>();
        int linked = 0;
        for (var face : Face.values()) {
            var spec = engine.node(pos.offset(face));
            var attached = spec == null || node == null || !(node.open(face) && spec.open(face.opposite())) ? Attached.NOTHING
                    : attached(spec.kind());
            if (attached != Attached.NOTHING) linked++;
            links.add(new SwitchView.Link(face.ordinal(), attached));
        }
        var segment = engine.segmentOf(pos);
        List<DeviceRow> devices = !manage ? List.of() : segment.devices().stream().limit(256)
                .map(d -> row(service, d, segment.names().getOrDefault(d.id(), ""), "", false, own))
                .toList();
        var health = linked == 0
                ? new Health(Health.Level.ATTENTION, Health.Msg.of("problem.nothing"),
                        List.of(new Health.Problem(Health.Msg.of("problem.nothing"), Health.Fix.SHOW_HELP, -1)))
                : new Health(Health.Level.ONLINE, segment.devices().isEmpty() ? Health.Msg.of(engine.idleInterface(pos)
                        ? "health.computer_off" : "health.switch_empty")
                        : segment.devices().size() == 1 ? Health.Msg.of("health.switch_one")
                        : Health.Msg.of("health.switch_many", segment.devices().size()), List.of());
        var counters = node == null ? null : engine.deviceCounters(pos);
        boolean counted = manage && counters != null;
        return new SwitchView(block, manage, revision(name), health, name, links, devices,
                counted ? counters.rxPackets() : 0, counted ? counters.rxBytes() : 0, counted ? counters.drops() : 0,
                manage && engine.deviceId(pos) != null ? engine.deviceId(pos).toString() : "",
                manage && engine.hasDevicePassword(pos),
                node == null || node.attribute(DeviceSettings.TIER).isEmpty() ? "standard"
                        : node.attribute(DeviceSettings.TIER),
                manage && engine.approval(pos), manage ? waiting(service, pos, own) : List.of(),
                manage ? engine.approved(pos).size() : 0);
    }

    static Screens.Result act(NetworkService service, NodePos pos, ScreenAction action) {
        if (action instanceof ScreenAction.SetApproval || action instanceof ScreenAction.ApproveDevice
                || action instanceof ScreenAction.RefuseDevice) {
            return approval(service, pos, action);
        }
        if (action instanceof ScreenAction.SetName set) {
            var name = RouterState.checkName(set.name());
            service.changeSettings(pos, java.util.Collections.singletonMap(DeviceSettings.NAME,
                    name.isEmpty() ? null : name));
            return done("saved");
        }
        if (action instanceof ScreenAction.SetPassword set) {
            dev.trunkline.mod.net.Managed.setDevicePassword(service, pos, set.password());
            return done(set.password().isEmpty() ? "password_removed" : "password_set");
        }
        return refused("invalid");
    }
}
