package dev.trunkline.mod.device;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.device.VaultBook;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.fax.FaxBlock;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.net.BackbonePairing;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.mod.net.TreeNbt;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * The parts of the network devices: router, switch, access point, tower, backbone terminal, registry node and
 * network interface. Not the desk phone or the fax machine, which are {@link EndpointParts}'; they only get the
 * part which keeps what every node of the network has: the device id by which routers know it, and a password.
 * A server rack has no configuration.
 *
 * <p>Owner: network. A device for which nothing is added here drops plain, as before.
 */
final class NetworkParts {
    /** The section of what a telephone or fax machine has as a node of the network. */
    private static final String NODE = "node";

    private NetworkParts() {
    }

    /** Adds the parts of the block entity at {@code pos} to {@code parts}. */
    static void add(ServerLevel level, BlockPos pos, BlockEntity entity, List<DeviceState> parts) {
        var service = NetworkService.current();
        if (service == null || service.engine() == null || !(entity instanceof DeviceBlockEntity device)
                || device.type().kind() == null) {
            return;
        }
        parts.add(new Node(service, level, pos, device));
    }

    /** A record is gone for good: drop whatever the world still holds for it under its last position. */
    static void discard(MinecraftServer server, VaultBook.Entry<DeviceRecord> erased) {
        var service = NetworkService.current();
        if (service == null || service.engine() == null || service.server() != server || erased.data() == null) {
            return;
        }
        var engine = service.engine();
        for (var section : erased.data().sections().values()) {
            if (section.contains("device")) engine.discardDevice(new DeviceId(section.getLong("device")));
        }
        // A terminal still paired with the lost one, at whose position nothing stands now.
        if (engine.node(NodePos.parse(erased.pos())) != null) return;
        for (var spec : engine.nodesOfKind(NodeKind.BACKBONE)) {
            if (spec.attribute(DeviceSettings.PAIR).equals(erased.pos())) {
                var changes = new HashMap<String, String>();
                changes.put(DeviceSettings.PAIR, null);
                service.changeSettings(spec.pos(), changes);
            }
        }
    }

    private static final class Node implements DeviceState {
        private final NetworkService service;
        private final DeviceBlockEntity device;
        private final NodePos node;
        private final DeviceType type;

        Node(NetworkService service, ServerLevel level, BlockPos pos, DeviceBlockEntity device) {
            this.service = service;
            this.device = device;
            this.node = Positions.node(level, pos);
            this.type = device.type();
        }

        private boolean telephone() {
            return type.kind() == NodeKind.PHONE;
        }

        private Map<String, String> defaults() {
            var out = DeviceSettings.defaults(type, node, device.owner());
            if (device.getBlockState().getBlock() instanceof NetworkBlock block) {
                block.fromState(device.getBlockState(), out);
            }
            return out;
        }

        @Override
        public String section() {
            return switch (type) {
                case ROUTER -> "router";
                case SWITCH -> "switch";
                case ACCESS_POINT -> "access_point";
                case TOWER -> "tower";
                case BACKBONE -> "backbone";
                case REGISTRY -> "registry";
                case NIC -> "nic";
                case TAP -> "cable_tap";
                case RELAY -> "network_relay";
                default -> NODE;
            };
        }

        @Override
        public CompoundTag exportState(HolderLookup.Provider registries) {
            return TreeNbt.write(service.engine().exportDevice(node));
        }

        @Override
        public void importState(CompoundTag state, DeviceState.Move move, HolderLookup.Provider registries) {
            var engine = service.engine();
            if (state.isEmpty() || engine.node(node) == null) return;
            // The telephone's service is bound to the id it started with; it starts again with the old one.
            if (telephone()) {
                service.faxes().blockRemoved(node);
                service.phones().blockRemoved(node);
            }
            engine.importDevice(node, TreeNbt.read(state));
            // The block may face another way than it did.
            var facing = new HashMap<String, String>();
            if (device.getBlockState().getBlock() instanceof NetworkBlock block) {
                block.fromState(device.getBlockState(), facing);
            }
            var now = engine.node(node).attributes();
            if (!now.entrySet().containsAll(facing.entrySet())) service.changeSettings(node, facing);
            var copy = new HashMap<>(engine.node(node).attributes());
            copy.remove(DeviceSettings.OWNER);
            device.setSettings(copy);
            if (telephone()) {
                if (device.getBlockState().getBlock() instanceof FaxBlock) service.faxes().blockPresent(node);
                else service.phones().blockPresent(node);
            }
            if (type == DeviceType.BACKBONE) repair(move);
        }

        /** A backbone link follows the terminal which moved, whichever of the two comes back first. */
        private void repair(DeviceState.Move move) {
            if (move.from().equals(move.to())) return;
            var engine = service.engine();
            var from = move.from().toString();
            var own = engine.node(node).attribute(DeviceSettings.PAIR);
            NodeSpec partner = own.isEmpty() ? null : engine.node(NodePos.parse(own));
            if (partner == null || !pairedWith(partner, from)) {
                partner = engine.nodesOfKind(NodeKind.BACKBONE).stream()
                        .filter(spec -> !spec.pos().equals(node) && pairedWith(spec, from)).findFirst().orElse(null);
            }
            if (partner == null) return;
            service.changeSettings(partner.pos(), Map.of(DeviceSettings.PAIR, node.toString()));
            service.changeSettings(node, Map.of(DeviceSettings.PAIR, partner.pos().toString()));
        }

        private static boolean pairedWith(NodeSpec spec, String position) {
            return spec.kind() == NodeKind.BACKBONE && spec.attribute(DeviceSettings.PAIR).equals(position);
        }

        @Override
        public boolean isDefault() {
            var engine = service.engine();
            if (engine.node(node) == null) {
                return device.settings().isEmpty() || device.settings().equals(defaults());
            }
            return telephone() ? !engine.secured(node)
                    && engine.node(node).attribute(DeviceSettings.ACCENT).isEmpty()
                    && engine.node(node).attribute(DeviceSettings.NAME).isEmpty()
                    : engine.keepsNothing(node, defaults());
        }

        @Override
        public void reset() {
            var engine = service.engine();
            if (telephone()) {
                engine.unsecure(node);
                if (engine.node(node) != null) DeviceNames.set(device, "");
                return;
            }
            // Empty, so that the defaults of wherever the block is and whoever owns it apply.
            if (engine.node(node) != null) {
                if (type == DeviceType.BACKBONE) BackbonePairing.unlink(service, node);
                var blank = new HashMap<>(defaults());
                if (device.owner() != null) blank.put(DeviceSettings.OWNER, device.owner().toString());
                // The tier is the hardware: a reset does not take an upgrade away.
                var tier = engine.node(node).attribute(DeviceSettings.TIER);
                if (!tier.isEmpty()) blank.put(DeviceSettings.TIER, tier);
                engine.resetDevice(node, blank);
            }
            device.setSettings(Map.of());
        }

        @Override
        public String label() {
            var engine = service.engine();
            var spec = engine.node(node);
            // The item's tooltip is for whoever holds it: a device with a password gives no name away.
            if (spec == null || Access.hasPassword(service, node)) return "";
            var own = DeviceNames.of(service, node);
            if (!own.isEmpty()) return own;
            var key = switch (type) {
                case ACCESS_POINT -> DeviceSettings.SSID;
                case TOWER -> DeviceSettings.CHANNEL;
                default -> null;
            };
            if (key == null) return "";
            var value = spec.attribute(key);
            return value.equals(defaults().get(key)) ? "" : value;
        }
    }
}
