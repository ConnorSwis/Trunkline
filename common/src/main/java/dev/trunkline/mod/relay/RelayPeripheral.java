package dev.trunkline.mod.relay;

import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.relay.RelayCommands;
import dev.trunkline.core.relay.Relays;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.peripheral.StationPeripheral;
import dev.trunkline.mod.peripheral.ProgramAccess;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code trunkline_relay}: redstone for a computer beside the relay, once the owner has switched attached control
 * on. Sides are top, bottom, front, back, left and right, seen from the relay's front. With a device password set
 * it needs {@code unlock} too.
 */
public final class RelayPeripheral extends StationPeripheral {
    private final NetworkRelayBlockEntity relay;
    private final Set<IComputerAccess> computers = ConcurrentHashMap.newKeySet();
    private final ProgramAccess budget = new ProgramAccess();

    RelayPeripheral(NetworkRelayBlockEntity relay) {
        super(relay);
        this.relay = relay;
    }

    @Override
    public void attach(IComputerAccess computer) {
        super.attach(computer);
        computers.add(computer);
    }

    @Override
    public void detach(IComputerAccess computer) {
        super.detach(computer);
        computers.remove(computer);
    }

    void changed(String side, int power) {
        var service = NetworkService.current();
        if (!relay.attached() || service == null || service.engine() == null) return;
        for (var computer : computers) {
            // The switch is the owner's permission; a password still has to be given.
            if (!mayLook(service.engine(), computer)) continue;
            computer.queueEvent("trunkline_relay", computer.getAttachmentName(), side, power);
        }
    }

    private void allowed(NetEngine engine, IComputerAccess computer) {
        if (relay.isRemoved()) throw new NetException("not_found", "the relay is gone");
        // Attached control is the owner's permission for the computers beside, as with a locker; a password, if one
        // is set, is still asked for.
        requireLook(engine, computer);
        if (!relay.attached()) {
            throw new NetException("denied", "attached control is off; the owner switches it on on the relay's screen");
        }
    }

    @LuaFunction(mainThread = true)
    public final Object[] getInput(IComputerAccess computer, String side) throws LuaException {
        return reply((service, engine) -> {
            allowed(engine, computer);
            return one(relay.input(relay.side(side)));
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] getOutput(IComputerAccess computer, String side) throws LuaException {
        return reply((service, engine) -> {
            allowed(engine, computer);
            return one(relay.output(relay.side(side)));
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] setOutput(IComputerAccess computer, String side, int power) throws LuaException {
        return reply((service, engine) -> {
            allowed(engine, computer);
            relay.output(relay.side(side), power);
            return one(true);
        });
    }

    /** The power coming in on every side, by name. */
    @LuaFunction(mainThread = true)
    public final Object[] getInputs(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            allowed(engine, computer);
            var out = new LinkedHashMap<String, Object>();
            for (var side : RelayCommands.SIDES) out.put(side, relay.input(relay.side(side)));
            return one(out);
        });
    }

    /**
     * What the screen says of the relay: {@code address, port, attached}, and with the device password also
     * {@code keySet} and {@code key}. Attached control only decides about the sides.
     */
    @Override
    protected void facts(NetworkService service, NetEngine engine, IComputerAccess computer, Map<String, Object> out) {
        if (relay.isRemoved() || !mayLook(engine, computer)) return;
        out.put("port", Relays.PORT);
        // A stranger's screen shows neither where the relay is nor how it is switched; the computers beside are told
        // once the owner has let them work it.
        if (!relay.attached() && !mayRead(engine, computer)) return;
        var address = relay.address();
        if (!address.isEmpty()) out.put("address", address);
        out.put("attached", relay.attached());
        if (engine.isUnlocked(computer.getID(), pos)) {
            out.put("keySet", !relay.key().isEmpty());
            if (!relay.key().isEmpty()) out.put("key", relay.key());
        }
    }

    /** A new key, which is returned; the old one stops working. */
    @LuaFunction(mainThread = true)
    public final Object[] newKey(IComputerAccess computer) throws LuaException {
        return reply((service, engine) -> {
            if (relay.isRemoved()) throw new NetException("not_found", "the relay is gone");
            ProgramAccess.requireManage(engine, computer.getID(), pos, "relay");
            budget.spend();
            relay.newKey();
            return one(relay.key());
        });
    }
}
