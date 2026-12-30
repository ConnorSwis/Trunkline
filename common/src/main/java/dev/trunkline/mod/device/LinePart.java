package dev.trunkline.mod.device;

import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.gui.phone.PhoneScreens;
import dev.trunkline.mod.net.NetworkService;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;

/**
 * The telephone line of a desk phone or a fax machine: its number and exchange account and the speaker. The device
 * password goes with the network's part of the record. All of it stays on the server. Calls under way and recent
 * calls are not kept: removing the block ends them.
 */
final class LinePart implements DeviceState {
    private final NodePos node;
    private final DeviceBlockEntity entity;

    LinePart(NodePos node, DeviceBlockEntity entity) {
        this.node = node;
        this.entity = entity;
    }

    /** The running engine, if it knows a device at {@code at}; else null. */
    private static NetEngine engine(NodePos at) {
        var service = NetworkService.current();
        var engine = service == null ? null : service.engine();
        return engine == null || engine.node(at) == null ? null : engine;
    }

    private static PhoneConfig config(NetEngine engine, NodePos at) {
        try {
            return engine.phones().config(engine.phones().hostId(at));
        } catch (NetException e) {
            return null; // not a telephone
        }
    }

    @Override
    public String section() {
        return "line";
    }

    @Override
    public CompoundTag exportState(HolderLookup.Provider registries) {
        var tag = new CompoundTag();
        if (entity.speaker()) tag.putBoolean("speaker", true);
        var engine = engine(node);
        if (engine == null) return tag;
        var config = config(engine, node);
        if (config != null) {
            tag.putString("number", config.number());
            if (config.domain() != null) tag.putString("domain", config.domain());
            if (config.exchange() != null) tag.putString("exchange", config.exchange());
            if (config.account() != null) tag.putString("account", config.account());
            if (config.password() != null) tag.putByteArray("password", config.password());
        }
        return tag;
    }

    @Override
    public void importState(CompoundTag state, DeviceState.Move move, HolderLookup.Provider registries) {
        entity.setSpeaker(state.getBoolean("speaker"));
        var to = move.to();
        var engine = engine(to);
        if (engine == null) {
            if (state.contains("number")) {
                TrunklineMod.LOG.error("Trunkline: the network does not know the telephone moved to {}", to);
            }
            return;
        }
        try {
            if (state.contains("number")) {
                engine.phones().configure(engine.phones().hostId(to), new PhoneConfig(state.getString("number"),
                        text(state, "domain"), text(state, "exchange"), text(state, "account"),
                        state.contains("password") ? state.getByteArray("password") : null));
            }
        } catch (NetException e) {
            TrunklineMod.LOG.error("Trunkline: the number of the telephone moved to {} could not be set: {}", to,
                    e.getMessage());
        }
    }

    private static String text(CompoundTag tag, String key) {
        return tag.contains(key) ? tag.getString(key) : null;
    }

    @Override
    public boolean isDefault() {
        if (entity.speaker()) return false;
        var engine = engine(node);
        return engine == null || config(engine, node) == null && !engine.hasDevicePassword(node);
    }

    @Override
    public void reset() {
        entity.setSpeaker(false);
        PhoneScreens.forget(node);
        var engine = engine(node);
        if (engine == null) return;
        try {
            if (config(engine, node) != null) {
                NetworkService.current().phones().hangup(node);
                engine.phones().configure(engine.phones().hostId(node), null);
            }
            engine.setDevicePassword(node, null);
        } catch (NetException e) {
            TrunklineMod.LOG.warn("Trunkline: the telephone at {} could not be reset: {}", node, e.getMessage());
        }
    }
}
