package dev.trunkline.api;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/** The network of one server. Call these methods on the server thread. */
public final class TrunklineNetwork {
    private final NetworkService service;

    TrunklineNetwork(NetworkService service) {
        this.service = service;
    }

    static <T> T call(Supplier<T> action) {
        try {
            return action.get();
        } catch (NetException e) {
            throw new TrunklineException(e.code, e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new TrunklineException("invalid", e.getMessage());
        }
    }

    /**
     * The host of a {@link NetworkNodeBlock.Role#SERVICE} block, started on first use. It asks for an address by
     * DHCP like any computer. Its sockets do not survive a server restart: ask again after one.
     */
    public ServiceHost serviceHost(ServerLevel level, BlockPos pos) {
        var node = Positions.node(level, pos);
        if (!(level.getBlockState(pos).getBlock() instanceof NetworkNodeBlock block)
                || block.role() != NetworkNodeBlock.Role.SERVICE) {
            throw new TrunklineException("invalid", "there is no service block there");
        }
        return call(() -> new ServiceHost(service.engine(), node, service.engine().builtinHost(node)));
    }

    /** Empty if there is no part of the network at that position. */
    public Optional<DeviceStatus> status(ServerLevel level, BlockPos pos) {
        var node = Positions.node(level, pos);
        return call(() -> service.engine().locked(() -> status(node)));
    }

    private Optional<DeviceStatus> status(NodePos pos) {
        var engine = service.engine();
        var spec = engine.node(pos);
        if (spec == null) return Optional.empty();
        var kind = spec.kind().name().toLowerCase(Locale.ROOT);
        var id = engine.deviceId(pos);
        if (spec.kind() == NodeKind.CABLE || spec.kind() == NodeKind.TOWER_MAST) {
            return Optional.of(new DeviceStatus(kind, null, false, 0, 0, 0, 0, 0));
        }
        boolean linked = engine.diagnoseDevice(pos).stream()
                .anyMatch(c -> (c.name().equals("link") || c.name().startsWith("port ")) && c.ok());
        var traffic = engine.deviceCounters(pos);
        return Optional.of(new DeviceStatus(kind, id == null ? null : id.toString(), linked, traffic.rxPackets(),
                traffic.txPackets(), traffic.rxBytes(), traffic.txBytes(), traffic.drops()));
    }

    /** The checks a device's peripheral reports from {@code diagnose()}. */
    public List<Diagnosis> diagnose(ServerLevel level, BlockPos pos) {
        var node = Positions.node(level, pos);
        return call(() -> service.engine().diagnoseDevice(node).stream()
                .map(c -> new Diagnosis(c.name(), c.ok(), c.detail())).toList());
    }
}
