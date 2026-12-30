package dev.trunkline.mod.gui.services;

import static dev.trunkline.mod.gui.services.ServiceScreens.Result.done;
import static dev.trunkline.mod.gui.services.ServiceScreens.Result.refused;

import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.gui.screen.Health;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.rack.RackManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;

/** The server rack's screen: whether its chunk is kept running, what is in it, and the limits. */
public final class RackScreen {
    private RackScreen() {
    }

    /** What a rack's chunk holds: a row for each kind of device, and the running computers on an interface. */
    public record Contents(List<Held> kept, int interfaces) {
    }

    public record Held(String kind, int count, int running) {
    }

    public static Contents contents(NetworkService service, NodePos pos) {
        var engine = service.engine();
        var counts = new TreeMap<String, int[]>();
        int interfaces = 0;
        for (var node : engine.nodesInChunk(pos.dim(), pos.x() >> 4, pos.z() >> 4)) {
            if (node.kind() == NodeKind.TOWER_MAST) continue;
            var count = counts.computeIfAbsent(kind(node.kind()), k -> new int[2]);
            count[0]++;
            if (node.kind() == NodeKind.NIC) {
                var computer = engine.diagnoseDevice(node.pos()).stream()
                        .filter(c -> c.name().equals("computer")).findFirst().orElse(null);
                if (computer != null && !String.valueOf(computer.detail()).equals("no computer attached")) {
                    interfaces++;
                    if (computer.ok()) count[1]++;
                }
            }
        }
        var kept = new ArrayList<Held>();
        counts.forEach((kind, count) -> kept.add(new Held(kind, count[0], count[1])));
        return new Contents(List.copyOf(kept), interfaces);
    }

    /** The racks of one owner which run now, or -1 if the rack has no owner. */
    public static int owned(NetworkService service, RackManager.Rack rack) {
        if (rack.owner().getMostSignificantBits() == 0 && rack.owner().getLeastSignificantBits() == 0) return -1;
        return (int) service.racks().list().stream().filter(r -> r.active() && r.owner().equals(rack.owner()))
                .count();
    }

    private static String reason(RackManager.Rack rack) {
        var key = rack.statusText().getContents() instanceof TranslatableContents t ? t.getKey() : "";
        return key.substring(key.lastIndexOf('.') + 1);
    }

    private static String kind(NodeKind kind) {
        return switch (kind) {
            case NIC -> "COMPUTER";
            case TOWER, TOWER_MAST -> "TOWER";
            default -> kind.name();
        };
    }

    static ServiceView.Rack view(NetworkService service, ServerPlayer player, BlockPos block, NodePos pos) {
        var engine = service.engine();
        var racks = service.racks();
        var config = service.config().racks;
        var rack = racks.get(pos);
        boolean manage = Permissions.canManage(service, player, pos);
        boolean operator = player.hasPermissions(2);
        if (rack == null) {
            var missing = Health.Msg.of("rack.health.missing");
            return new ServiceView.Rack(block, manage, operator, 0, new Health(Health.Level.OFF, missing, List.of()),
                    false, false, missing, 0, 0, -1, -1, -1, -1, -1, List.of(), "");
        }
        var reason = rack.active() ? "working" : reason(rack);
        var health = rack.active()
                ? new Health(Health.Level.ONLINE, Health.Msg.of("rack.health.working"), List.of())
                : new Health(rack.enabled() && !reason.equals("off") ? Health.Level.ATTENTION : Health.Level.OFF,
                        Health.Msg.of("rack.health." + reason),
                        List.of(new Health.Problem(Health.Msg.of("rack.problem." + reason), Health.Fix.SHOW_HELP, -1)));
        // What is in the chunk is for those who may manage the rack.
        var contents = manage ? contents(service, pos) : new Contents(List.of(), 0);
        var list = racks.list();
        int owned = !manage ? -1 : owned(service, rack);
        boolean unowned = rack.owner().getMostSignificantBits() == 0 && rack.owner().getLeastSignificantBits() == 0;
        return new ServiceView.Rack(block, manage, operator, Objects.hash(rack.enabled()) & 0x7FFFFFFF, health,
                rack.enabled(), rack.active(), Health.Msg.of("rack.health." + reason),
                manage ? rack.loadedTicks() / 20 : -1, manage ? contents.interfaces() : -1, manage ? rack.maxInterfaces() : -1,
                owned, unowned || !manage ? -1 : config.maxPerPlayer,
                operator ? (int) list.stream().filter(RackManager.Rack::active).count() : -1,
                operator ? config.maxGlobal : -1, contents.kept().stream()
                        .map(k -> new ServiceView.Kept(k.kind(), k.count(), k.running())).toList(), manage ? rack.device().toString() : "");
    }

    static ServiceScreens.Result act(NetworkService service, ServerPlayer player, NodePos pos, ServiceAction action) {
        if (!(action instanceof ServiceAction.SetRack set)) return refused("invalid");
        if (!player.hasPermissions(2)) return refused("operator");
        if (!service.racks().setEnabled(pos, set.enabled())) return refused("gone");
        return done(set.enabled() ? "rack_on" : "rack_off");
    }
}
