package dev.trunkline.mod.gui.screen;

import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.firewall.Firewall;
import dev.trunkline.core.locker.Keypad;
import dev.trunkline.core.locker.LockerBook;
import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.phone.PhoneEndpoint;
import dev.trunkline.core.relay.RelayCommands;
import dev.trunkline.core.relay.Relays;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.core.router.RouterTier;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.diag.Radio;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.fax.FaxBook;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.mod.tap.CableTapBlockEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;

/**
 * Builds a {@link FactsView}. Every figure is read from the object or setting which enforces it, so that the page
 * cannot say something the server does not do. It holds limits of the hardware and of this server only: nothing
 * about who uses the device. Server thread only.
 */
public final class Facts {
    private Facts() {
    }

    private static final class Rows {
        final List<FactsView.Row> list = new ArrayList<>();

        void add(String label, String value, Object... args) {
            list.add(new FactsView.Row(Health.Msg.of("facts.n." + label), Health.Msg.of("facts.v." + value, args)));
        }

        /** A figure which is only a number or a name. */
        void plain(String label, Object value) {
            add(label, "plain", value);
        }

        /** A rate in bytes a second. */
        void rate(String label, long bytesPerSecond) {
            if (bytesPerSecond >= 1024 && bytesPerSecond % 1024 == 0) add(label, "kib_s", bytesPerSecond / 1024);
            else add(label, "b_s", bytesPerSecond);
        }

        void blocks(String label, int blocks) {
            add(label, "blocks", blocks);
        }

        /** -1 means that there is no limit, as in the configuration. */
        void quota(String label, int limit) {
            if (limit < 0) add(label, "unlimited");
            else plain(label, limit);
        }
    }

    /** The facts of the block at {@code pos}, or null if the player is not at it or it is not a device. */
    public static FactsView of(ServerPlayer player, BlockPos pos) {
        var service = NetworkService.current();
        var level = player.serverLevel();
        if (service == null || service.engine() == null || !level.isLoaded(pos)
                || player.position().distanceToSqr(pos.getCenter()) > Permissions.REACH * Permissions.REACH
                || !(level.getBlockEntity(pos) instanceof DeviceBlockEntity entity)) {
            return null;
        }
        var type = entity.type();
        var at = Positions.node(level, pos);
        // A locked device tells nothing.
        if (Access.locked(service, player, at)) return null;
        var node = service.engine().node(at);
        var state = level.getBlockState(pos);
        int comparator = state.hasAnalogOutputSignal() ? state.getAnalogOutputSignal(level, pos) : -1;
        var kind = switch (type) {
            case NIC -> "interface";
            case SWITCH -> "switch";
            case RACK -> "rack";
            case PHONE -> "phone";
            case FAX -> "fax";
            default -> type.name().toLowerCase(Locale.ROOT);
        };
        var rows = new Rows();
        fill(rows, service, kind, at, node);
        return new FactsView(pos.immutable(), kind, type.peripheralType(), comparator, entity.accent(), rows.list);
    }

    private static void fill(Rows rows, NetworkService service, String kind, NodePos at, NodeSpec node) {
        var engine = service.engine();
        var config = service.config();
        NetLimits limits = engine.limits();
        var tier = node == null ? RouterTier.STANDARD : RouterTier.of(node);
        switch (kind) {
            case "router" -> {
                rows.rate("copper_rate", tier.copperKiB * 1024L);
                rows.rate("fiber_rate", tier.fiberKiB * 1024L);
                rows.rate("forward_rate", tier.forwardKiB * 1024L);
                rows.plain("ports", RouterState.PORTS);
                rows.plain("nat", tier.natEntries);
                rows.plain("forwards", tier.forwards);
                rows.plain("peers", tier.peers);
                rows.plain("peer_routes", tier.peerRoutes);
                rows.plain("firewall", Firewall.MAX_RULES);
                rows.plain("static_routes", RouterState.MAX_STATIC_ROUTES);
                rows.plain("leases", limits.maxLeases);
                rows.plain("customers", dev.trunkline.core.service.CustomerBook.MAX_RECORDS);
            }
            case "switch" -> {
                rows.plain("ports", RouterState.PORTS);
                rows.rate("copper_rate", tier.copperKiB * 1024L);
                rows.rate("fiber_rate", tier.fiberKiB * 1024L);
                rows.blocks("copper_run", limits.copperRun);
                rows.blocks("fiber_run", limits.fiberRun);
                rows.add("queue", "packets", limits.portQueuePackets);
            }
            case "access_point" -> {
                rows.blocks("range", node == null ? limits.apRange : Radio.range(engine, node));
                if (limits.sharedCapacity) rows.rate("airtime", limits.radioSharedBytes);
                rows.rate("per_sender", limits.radioBytesPerTick * 20L);
                rows.blocks("copper_run", limits.copperRun);
                rows.blocks("fiber_run", limits.fiberRun);
            }
            case "tower" -> {
                int masts = Radio.masts(engine, at);
                rows.blocks("range", node == null ? limits.towerRange : Radio.range(engine, node));
                rows.blocks("base_range", limits.towerRange);
                rows.add("mast_range", "per_mast", limits.mastRange);
                rows.add("masts", "of", masts, limits.maxMasts);
                if (limits.sharedCapacity) rows.rate("airtime", limits.radioSharedBytes);
                rows.rate("per_sender", limits.radioBytesPerTick * 20L);
            }
            case "interface" -> {
                rows.plain("computers", 1);
                rows.add("run", "copper_fiber", limits.copperRun, limits.fiberRun);
                rows.plain("sockets", limits.maxSockets);
                rows.add("datagram", "bytes", limits.maxDatagram);
                rows.add("packet_rate", "packets_s", limits.hostPacketsPerTick * 20);
                rows.plain("interfaces", limits.maxInterfaces);
            }
            case "backbone" -> {
                var pair = node == null ? "" : node.attribute(DeviceSettings.PAIR);
                var other = pair.isEmpty() ? null : engine.node(NodePos.parse(pair));
                // The same test the engine's capacity makes: both ends must be upgraded.
                boolean fast = node != null && other != null && node.attribute("tier").equals("enterprise")
                        && other.attribute("tier").equals("enterprise");
                if (limits.sharedCapacity) {
                    rows.rate("link_rate", fast ? limits.backboneFastBytes : limits.backboneSharedBytes);
                    rows.rate("upgraded_rate", limits.backboneFastBytes);
                    rows.add("delay", "ms", limits.backboneExtraUs / 1000);
                }
                rows.plain("partners", 1);
                if (other != null && !other.pos().dim().equals(at.dim())) {
                    rows.rate("cross_rate", config.network.crossBytesPerTick * 20L);
                }
            }
            case "terminal" -> {
                rows.plain("cables", 2);
                rows.blocks("copper_run", limits.copperRun);
                rows.blocks("fiber_run", limits.fiberRun);
            }
            case "registry" -> {
                rows.plain("endings", "." + String.join(", .", config.registry.tlds));
                rows.quota("per_owner", config.registry.quotaPerOwner);
                rows.quota("per_computer", config.registry.quotaPerComputer);
                rows.quota("per_player", config.registry.quotaPerPlayer);
                if (config.registry.leaseDays <= 0) rows.add("lease", "forever");
                else rows.add("lease", "days", config.registry.leaseDays);
                rows.plain("domains", config.registry.maxDomains);
                rows.plain("delegates", config.registry.delegatesMax);
            }
            case "rack" -> {
                rows.quota("racks_player", config.racks.maxPerPlayer);
                rows.quota("racks_server", config.racks.maxGlobal);
                rows.quota("rack_interfaces", config.racks.maxInterfaces);
                rows.add("rack_area", "chunk");
                if (config.racks.offlineExpiryHours <= 0) rows.add("rack_away", "forever");
                else rows.add("rack_away", "hours", config.racks.offlineExpiryHours);
            }
            case "phone" -> {
                rows.add("message", "bytes", PhoneEndpoint.MAX_MESSAGE_BYTES);
                rows.rate("call_rate", limits.callBytes);
                rows.blocks("copper_run", limits.copperRun);
                rows.blocks("fiber_run", limits.fiberRun);
            }
            case "fax" -> {
                rows.plain("fax_pages", FaxDocument.MAX_PAGES);
                rows.add("fax_page", "bytes", FaxDocument.MAX_PAGE_BYTES);
                rows.plain("fax_sent", FaxBook.MAX_SENT);
                rows.plain("fax_contacts", FaxBook.MAX_CONTACTS);
                rows.plain("fax_blocked", FaxBook.MAX_BLOCKED);
                rows.add("fax_rate", "per_minute", config.fax.sendPerMinute);
            }
            case "locker" -> {
                rows.plain("slots", LockerBook.SLOTS);
                rows.plain("code", 4);
                rows.plain("wrong", Keypad.WRONG);
                rows.add("lockout", "seconds", Keypad.LOCKED / 20);
                rows.blocks("copper_run", limits.copperRun);
                rows.blocks("fiber_run", limits.fiberRun);
            }
            case "tap" -> {
                rows.add("tap_queue", "packets", CableTapBlockEntity.MAX_PACKETS);
                rows.add("tap_bytes", "kib", CableTapBlockEntity.MAX_BYTES / 1024);
                rows.blocks("copper_run", limits.copperRun);
                rows.blocks("fiber_run", limits.fiberRun);
                rows.add("tap_config", config.tap.enabled ? "on" : "off");
            }
            case "relay" -> {
                rows.plain("relay_port", Relays.PORT);
                rows.plain("relay_sides", 6);
                rows.add("relay_power", "zero_to", 15);
                rows.add("relay_message", "bytes", RelayCommands.MAX_BODY);
                rows.blocks("copper_run", limits.copperRun);
                rows.blocks("fiber_run", limits.fiberRun);
            }
            default -> {
            }
        }
    }
}
