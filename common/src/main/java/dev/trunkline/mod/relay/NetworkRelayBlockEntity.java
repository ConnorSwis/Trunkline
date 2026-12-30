package dev.trunkline.mod.relay;

import dan200.computercraft.api.peripheral.IPeripheral;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.relay.RelayCommands;
import dev.trunkline.core.relay.RelayKey;
import dev.trunkline.core.relay.Relays;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.block.FacingDeviceBlock;
import dev.trunkline.mod.device.DeviceNames;
import dev.trunkline.mod.device.DeviceState;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What a relay gives on each side, its key and whether computers beside it may control it. All saved here, so the
 * outputs survive a restart. It answers on the network through a built-in host while its chunk is loaded. Server
 * thread only, but for {@link #key} which the network reads from its own threads.
 */
public final class NetworkRelayBlockEntity extends DeviceBlockEntity {
    /** Outputs and last seen inputs, by the number of the direction. */
    private final int[] outputs = new int[6];
    private final int[] inputs = new int[6];
    private volatile String key = "";
    private boolean attached;
    /** The built-in host which answers for this block entity, or 0. */
    private int hostId;
    private RelayPeripheral computers;
    /** Restored outputs which the neighbours have not been told of yet. */
    private boolean unannounced;

    private final Relays.Handler handler = new Relays.Handler() {
        @Override
        public String key() {
            return key;
        }

        @Override
        public void call(String body, Consumer<String> reply) {
            var service = NetworkService.current();
            if (service == null) return;
            service.server().execute(() -> reply.accept(isRemoved()
                    ? "{\"ok\":false,\"code\":\"unloaded\",\"message\":\"the relay's chunk is not loaded; "
                    + "it works only while a player is near or a server rack holds the chunk\"}"
                    : RelayCommands.run(target(), body)));
        }
    };

    public NetworkRelayBlockEntity(BlockPos pos, BlockState state) {
        super(ModContent.RELAY_ENTITY, pos, state);
    }

    @Override
    public IPeripheral peripheral() {
        if (computers == null && level != null && !level.isClientSide) computers = new RelayPeripheral(this);
        return computers;
    }

    // ---- sides, as a computer names them, seen from the front ----

    public Direction side(String name) {
        var front = getBlockState().getValue(FacingDeviceBlock.FACING);
        return switch (name) {
            case "top" -> Direction.UP;
            case "bottom" -> Direction.DOWN;
            case "front" -> front;
            case "back" -> front.getOpposite();
            case "left" -> front.getCounterClockWise();
            case "right" -> front.getClockWise();
            default -> throw new NetException("invalid", "sides are top, bottom, front, back, left and right");
        };
    }

    public String sideName(Direction side) {
        for (var name : RelayCommands.SIDES) {
            if (side(name) == side) return name;
        }
        return "front";
    }

    public int output(Direction side) {
        return outputs[side.get3DDataValue()];
    }

    /** The redstone power which comes in on a side. */
    public int input(Direction side) {
        return level == null ? 0 : level.getSignal(getBlockPos().relative(side), side);
    }

    public void output(Direction side, int power) {
        if (power < 0 || power > 15) throw new NetException("invalid", "a power is a whole number from 0 to 15");
        if (outputs[side.get3DDataValue()] == power || !(level instanceof ServerLevel server)) return;
        outputs[side.get3DDataValue()] = power;
        setChanged();
        showPowered(server);
        server.updateNeighborsAt(getBlockPos(), getBlockState().getBlock());
    }

    /**
     * The block was turned: the outputs turn with it, so that the side a program called "back" is still "back".
     */
    void turned(Direction from, Direction to) {
        var before = outputs.clone();
        for (var side : Direction.Plane.HORIZONTAL) {
            var now = side;
            for (var at = from; at != to; at = at.getClockWise()) now = now.getClockWise();
            outputs[now.get3DDataValue()] = before[side.get3DDataValue()];
        }
        setChanged();
    }

    /** Shows restored outputs and tells the neighbours of them. */
    void announce() {
        if (!(level instanceof ServerLevel server)) return;
        unannounced = false;
        showPowered(server);
        server.updateNeighborsAt(getBlockPos(), getBlockState().getBlock());
        readInputs();
    }

    /** At the next tick, so that nothing changes the world from inside a load or a look at the lights. */
    private void announceSoon() {
        if (level instanceof ServerLevel server) server.scheduleTick(getBlockPos(), getBlockState().getBlock(), 1);
    }

    public boolean powered() {
        for (int power : outputs) {
            if (power > 0) return true;
        }
        return false;
    }

    private void showPowered(ServerLevel server) {
        var state = getBlockState();
        DeviceStates.show(server, getBlockPos(), state, state.setValue(DeviceStates.POWERED, powered()));
    }

    /** Something beside the relay changed: programs hear of the inputs which did. */
    void readInputs() {
        for (var side : Direction.values()) {
            int now = input(side);
            if (inputs[side.get3DDataValue()] == now) continue;
            inputs[side.get3DDataValue()] = now;
            if (attached && computers != null) computers.changed(sideName(side), now);
        }
    }

    // ---- network ----

    /** Has this relay answer on its built-in host; called at each look at the lights. */
    public void ensure() {
        var service = NetworkService.current();
        if (service == null || service.engine() == null || level == null) return;
        var engine = service.engine();
        var pos = Positions.node(level, getBlockPos());
        if (unannounced) announceSoon();
        if (engine.node(pos) == null) return;
        int host = engine.builtinHost(pos).id;
        if (host == hostId) return;
        // Whatever answered for an earlier block entity here gives way.
        engine.relays().remove(host);
        engine.relays().attach(host, handler);
        hostId = host;
    }

    /** The address the relay answers on, or "" while it has none. */
    public String address() {
        var service = NetworkService.current();
        if (service == null || service.engine() == null || level == null) return "";
        var engine = service.engine();
        var pos = Positions.node(level, getBlockPos());
        if (engine.node(pos) == null) return "";
        var host = engine.builtinHost(pos);
        return engine.locked(() -> {
            for (var info : host.interfaces()) {
                if (info.up() && info.address() != null) return info.address().address().toString();
            }
            return "";
        });
    }

    public String key() {
        return key;
    }

    /** Makes a key, or another one: the old one stops working. */
    public void newKey() {
        key = RelayKey.generate();
        setChanged();
    }

    public boolean attached() {
        return attached;
    }

    public void setAttached(boolean on) {
        attached = on;
        setChanged();
    }

    public String name() {
        return DeviceNames.of(this);
    }

    private RelayCommands.Target target() {
        return new RelayCommands.Target() {
            @Override
            public int input(String side) {
                return NetworkRelayBlockEntity.this.input(side(side));
            }

            @Override
            public int output(String side) {
                return NetworkRelayBlockEntity.this.output(side(side));
            }

            @Override
            public void output(String side, int power) {
                NetworkRelayBlockEntity.this.output(side(side), power);
            }

            @Override
            public String name() {
                return NetworkRelayBlockEntity.this.name();
            }

            @Override
            public void name(String name) {
                DeviceNames.set(NetworkRelayBlockEntity.this, DeviceNames.clean(name));
            }
        };
    }

    // ---- what stays with a relay which is moved ----

    public DeviceState vaultPart() {
        return new DeviceState() {
            @Override
            public String section() {
                return "relay";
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
                setChanged();
                announceSoon();
            }

            @Override
            public boolean isDefault() {
                return key.isEmpty() && !attached;
            }

            @Override
            public void reset() {
                key = "";
                attached = false;
                for (var side : Direction.values()) output(side, 0);
                setChanged();
            }
        };
    }

    private void save(CompoundTag tag) {
        if (!key.isEmpty()) tag.putString("key", key);
        if (attached) tag.putBoolean("attached", true);
        if (powered()) tag.putIntArray("outputs", outputs.clone());
    }

    private void load(CompoundTag tag) {
        key = tag.getString("key");
        attached = tag.getBoolean("attached");
        var stored = tag.getIntArray("outputs");
        for (int i = 0; i < outputs.length; i++) {
            outputs[i] = i < stored.length ? Math.clamp(stored[i], 0, 15) : 0;
        }
        unannounced = powered();
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        save(tag);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        load(tag);
    }
}
