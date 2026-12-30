package dev.trunkline.mod.lamp;

import dan200.computercraft.api.peripheral.IPeripheral;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.device.DeviceHolder;
import dev.trunkline.mod.device.DeviceState;
import dev.trunkline.mod.peripheral.PeripheralBlockEntity;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A signal lamp's owner and, if somebody gave it one, its own colour and pattern. Without them it copies the device
 * it is fixed to, and only its block state changes. Clients are sent the colour and nothing else. Server thread
 * only, but for loading.
 */
public final class SignalLampBlockEntity extends PeripheralBlockEntity implements DeviceHolder {
    /** The colour a lamp has when it was given a pattern and no colour. */
    public static final int WHITE = 0xF2F2E8;

    private UUID owner;
    private UUID deviceId;
    private boolean parked;
    /** The lamp's own colour, or -1 while it copies. */
    private int rgb = -1;
    private String name = "";
    private DeviceStates.Pattern pattern = DeviceStates.Pattern.STEADY;
    private IPeripheral peripheral;

    public SignalLampBlockEntity(BlockPos pos, BlockState state) {
        super(ModContent.LAMP_ENTITY, pos, state);
    }

    public String name() {
        return name;
    }

    /** The lamp's own name, already checked; "" for none. */
    public void setName(String next) {
        name = next;
        setChanged();
    }

    public boolean manual() {
        return rgb >= 0;
    }

    /** The lamp's own colour, or -1 while it copies the device behind it. */
    public int rgb() {
        return rgb;
    }

    public boolean mayManage(Player player) {
        return player.hasPermissions(2) || player.getUUID().equals(owner);
    }

    /** A colour of its own. A lamp which copied or was off shows it steadily. */
    public void colour(int next) {
        var shown = getBlockState().getValue(DeviceStates.PATTERN);
        set(next, manual() && shown != DeviceStates.Pattern.OFF ? shown : DeviceStates.Pattern.STEADY);
    }

    public void set(int colour, DeviceStates.Pattern next) {
        boolean recolour = rgb != (colour & 0xFFFFFF);
        rgb = colour & 0xFFFFFF;
        pattern = next;
        changed(recolour);
    }

    /** Back to copying the device behind it. */
    public void clear() {
        boolean recolour = rgb >= 0;
        rgb = -1;
        changed(recolour);
    }

    /** The next pattern, as a click of the owner does it. */
    public void cycle() {
        var shown = getBlockState().getValue(DeviceStates.PATTERN);
        var next = DeviceStates.Pattern.values()[(shown.ordinal() + 1) % DeviceStates.Pattern.values().length];
        set(manual() ? rgb : WHITE, next);
    }

    private void changed(boolean recolour) {
        setChanged();
        refresh();
        if (recolour && level instanceof ServerLevel server) {
            server.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    /** Puts the pattern into the block state. */
    void refresh() {
        if (!(level instanceof ServerLevel server)) return;
        var state = getBlockState();
        var next = manual() ? pattern
                : SignalLampBlock.copied(server.getBlockState(worldPosition.relative(state.getValue(SignalLampBlock.FACE))));
        DeviceStates.show(server, worldPosition, state, state.setValue(DeviceStates.PATTERN, next));
    }

    @Override
    public IPeripheral peripheral() {
        if (peripheral == null && level != null && !level.isClientSide) peripheral = new LampPeripheral(this);
        return peripheral;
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
        return parked;
    }

    @Override
    public void setDeviceParked(boolean parked) {
        this.parked = parked;
    }

    /** What stays with a lamp which is moved. */
    public DeviceState vaultPart() {
        return new DeviceState() {
            @Override
            public String section() {
                return "lamp";
            }

            @Override
            public CompoundTag exportState(HolderLookup.Provider registries) {
                var tag = new CompoundTag();
                save(tag);
                return tag;
            }

            @Override
            public void importState(CompoundTag state, DeviceState.Move move, HolderLookup.Provider registries) {
                load(state);
                changed(true);
            }

            @Override
            public boolean isDefault() {
                return !manual() && name.isEmpty();
            }

            @Override
            public void reset() {
                name = "";
                clear();
            }

            @Override
            public String label() {
                return name;
            }
        };
    }

    private void save(CompoundTag tag) {
        if (!name.isEmpty()) tag.putString("name", name);
        if (!manual()) return;
        tag.putInt("rgb", rgb);
        tag.putString("pattern", pattern.getSerializedName());
    }

    private void load(CompoundTag tag) {
        name = tag.getString("name");
        rgb = tag.contains("rgb") ? tag.getInt("rgb") : -1;
        if (rgb > 0xFFFFFF) rgb &= 0xFFFFFF;
        var named = DeviceStates.Pattern.named(tag.getString("pattern"));
        pattern = named == null ? DeviceStates.Pattern.STEADY : named;
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (owner != null) tag.putUUID("owner", owner);
        if (deviceId != null) tag.putUUID("device", deviceId);
        save(tag);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        owner = tag.hasUUID("owner") ? tag.getUUID("owner") : null;
        deviceId = tag.hasUUID("device") ? tag.getUUID("device") : null;
        int before = rgb;
        load(tag);
        // On a client the colour is part of the section's mesh, which has to be built again.
        if (level != null && level.isClientSide && before != rgb) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_IMMEDIATE);
        }
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        var tag = new CompoundTag();
        tag.putInt("rgb", rgb);
        return tag;
    }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
