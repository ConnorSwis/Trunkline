package dev.trunkline.mod.block;

import dan200.computercraft.api.peripheral.IPeripheral;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.device.DeviceHolder;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.mod.peripheral.PeripheralBlockEntity;
import dev.trunkline.mod.peripheral.Peripherals;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Remembers who owns a device and keeps a copy of its settings. The network has the authoritative copy, so
 * unloading this block entity changes nothing there; this one restores a node the network has lost. Only the
 * accent colour is sent to clients.
 */
public class DeviceBlockEntity extends PeripheralBlockEntity implements DeviceHolder {
    private UUID owner;
    private UUID deviceId;
    private boolean deviceParked;
    private Map<String, String> settings = new HashMap<>();
    private boolean speaker;
    private boolean notice;
    private IPeripheral peripheral;
    /**
     * Game time at which clients last had something to be told. A block's data is sent with a change of its state
     * only then: lights and lamps change the state all the time, and the data does not change with them.
     */
    private long newsAt = -10;

    public DeviceBlockEntity(BlockPos pos, BlockState state) {
        super(ModContent.DEVICE_ENTITY, pos, state);
    }

    /** For devices which keep more than settings. */
    protected DeviceBlockEntity(net.minecraft.world.level.block.entity.BlockEntityType<?> type, BlockPos pos,
            BlockState state) {
        super(type, pos, state);
    }

    @Override
    public UUID deviceId() {
        return deviceId;
    }

    @Override
    public void setDeviceId(UUID id) {
        deviceId = id;
    }

    @Override
    public boolean deviceParked() {
        return deviceParked;
    }

    @Override
    public void setDeviceParked(boolean parked) {
        deviceParked = parked;
    }

    @Override
    public UUID owner() {
        return owner;
    }

    @Override
    public void setOwner(UUID owner) {
        this.owner = owner;
        setChanged();
    }

    public Map<String, String> settings() {
        return Map.copyOf(settings);
    }

    public void setSettings(Map<String, String> next) {
        int before = accent();
        settings = new HashMap<>(next);
        setChanged();
        if (accent() != before) tellClients();
    }

    /** The device's own accent colour, or {@link Accent#NONE}. */
    public int accent() {
        return Accent.parse(settings.get(DeviceSettings.ACCENT));
    }

    /**
     * Sets or takes away ({@link Accent#NONE}) the accent colour: in the network if the device is part of it, so
     * that it stays with the device when it is moved, else in this block entity. The caller has checked who is
     * asking. Server thread only.
     */
    public void setAccent(int rgb) {
        var value = rgb < 0 ? null : Accent.format(rgb);
        var service = NetworkService.current();
        var node = level == null ? null : Positions.node(level, getBlockPos());
        if (service != null && service.engine() != null && service.engine().node(node) != null) {
            service.changeSettings(node, java.util.Collections.singletonMap(DeviceSettings.ACCENT, value));
            return;
        }
        var next = new HashMap<>(settings);
        if (value == null) next.remove(DeviceSettings.ACCENT);
        else next.put(DeviceSettings.ACCENT, value);
        setSettings(next);
    }

    private void news() {
        if (level != null && !level.isClientSide) newsAt = level.getGameTime();
    }

    /** What clients are told of this block has changed: it goes out with the next changes of the chunk. */
    protected void tellClients() {
        if (level != null && !level.isClientSide) {
            news();
            level.sendBlockUpdated(getBlockPos(), getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    /** Clients are told the accent colour and nothing else. */
    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        var tag = new CompoundTag();
        tag.putInt(DeviceSettings.ACCENT, accent());
        return tag;
    }

    /**
     * Only while there is news; a client which loads the chunk later has it from {@link #getUpdateTag}. A change is
     * sent in the tick it was made in or the next, depending on when in the tick it was made.
     */
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return level != null && level.getGameTime() - newsAt <= 1 ? ClientboundBlockEntityDataPacket.create(this) : null;
    }

    /** A block entity new in its place: a client may hold the one which was there before. */
    @Override
    public void setLevel(net.minecraft.world.level.Level level) {
        super.setLevel(level);
        news();
    }

    /** Phones only: whether the call is also played out loud at the block. */
    public boolean speaker() {
        return speaker;
    }

    public void setSpeaker(boolean speaker) {
        this.speaker = speaker;
        setChanged();
    }

    /** Phones only: a call rang unanswered since the screen was last opened. */
    public boolean notice() {
        return notice;
    }

    public void setNotice(boolean notice) {
        if (this.notice == notice) return;
        this.notice = notice;
        setChanged();
    }

    public DeviceType type() {
        return ((DeviceBlock) getBlockState().getBlock()).type();
    }

    @Override
    public IPeripheral peripheral() {
        if (peripheral == null && level != null && !level.isClientSide) peripheral = Peripherals.create(this);
        return peripheral;
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (owner != null) tag.putUUID("owner", owner);
        if (deviceId != null) tag.putUUID("device", deviceId);
        if (!settings.isEmpty()) {
            var stored = new CompoundTag();
            settings.forEach(stored::putString);
            tag.put("settings", stored);
        }
        if (speaker) tag.putBoolean("speaker", true);
        if (notice) tag.putBoolean("notice", true);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        int accentBefore = accent();
        var ownerBefore = owner;
        owner = tag.hasUUID("owner") ? tag.getUUID("owner") : null;
        deviceId = tag.hasUUID("device") ? tag.getUUID("device") : null;
        var stored = tag.getCompound("settings");
        settings = new HashMap<>();
        for (var key : stored.getAllKeys()) settings.put(key, stored.getString(key));
        speaker = tag.getBoolean("speaker");
        notice = tag.getBoolean("notice");
        // What a client is sent; on a server the accent is among the settings.
        if (tag.contains(DeviceSettings.ACCENT, net.minecraft.nbt.Tag.TAG_INT)) {
            int rgb = tag.getInt(DeviceSettings.ACCENT);
            if (rgb >= 0) settings.put(DeviceSettings.ACCENT, Accent.format(rgb));
            // The colour is part of the section's mesh, which has to be built again.
            if (level != null && level.isClientSide) {
                level.sendBlockUpdated(getBlockPos(), getBlockState(), getBlockState(), Block.UPDATE_IMMEDIATE);
            }
        }
        // Given by a command or an item while the block stands; a chunk being loaded has no level yet.
        if (accent() != accentBefore || !java.util.Objects.equals(owner, ownerBefore)) news();
    }
}
