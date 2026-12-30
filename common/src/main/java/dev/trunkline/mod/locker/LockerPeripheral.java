package dev.trunkline.mod.locker;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import dev.trunkline.core.LuaValues;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.locker.LockerBook;
import dev.trunkline.core.locker.LockerException;
import dev.trunkline.mod.gui.LockedPackets;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.peripheral.StationPeripheral;
import dev.trunkline.mod.peripheral.ProgramAccess;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;

/**
 * A locker attached to a computer ({@code trunkline.locker}). Once the owner has switched attached control on
 * (it starts off), whoever can put a computer against the block, or cable to it with a modem, controls it. Slots
 * are 1 to 6. The calls which read codes, keys and networks or take things out need the device password too
 * ({@code unlock}).
 * Failures are {@code nil, code, message}.
 */
public final class LockerPeripheral extends StationPeripheral {
    private final LockerBlockEntity locker;
    private final Set<IComputerAccess> computers = ConcurrentHashMap.newKeySet();
    private final ProgramAccess budget = new ProgramAccess();

    public LockerPeripheral(LockerBlockEntity locker) {
        super(locker);
        this.locker = locker;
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

    void queue(int slot, String what) {
        // With attached control off the computers beside have nothing to do with the locker.
        if (!locker.entry().attached) return;
        for (var computer : computers) {
            computer.queueEvent("trunkline_locker", computer.getAttachmentName(), slot + 1, what);
        }
    }

    /** As for everything else, a computer renames a locker once its owner has let computers control it. */
    @Override
    protected void requireRename(dev.trunkline.core.engine.NetEngine engine, IComputerAccess computer) {
        if (!locker.entry().attached) throw new NetException("denied", "attached control is off");
    }

    @Override
    protected void requireNameRead(dev.trunkline.core.engine.NetEngine engine, IComputerAccess computer) {
        var service = dev.trunkline.mod.net.NetworkService.current();
        if (!locker.entry().attached && service != null && dev.trunkline.mod.gui.Access.hasPassword(service, pos)) {
            throw new NetException("denied", "the device is locked");
        }
    }

    /** A network password has nothing to do with a locker. */
    @Override
    protected void requireReset(dev.trunkline.core.engine.NetEngine engine, IComputerAccess computer) {
        throw new NetException("denied", "a locker is reset by its owner");
    }

    private interface Call {
        Object run() throws LuaException;
    }

    private Object[] control(Call call) throws LuaException {
        if (locker.isRemoved()) return new Object[] { null, "not_found", "the locker is gone" };
        if (!locker.entry().attached) {
            return new Object[] { null, "denied", "attached control is off; the owner switches it on on the Network page" };
        }
        try {
            return new Object[] { LuaValues.fresh(call.run()) };
        } catch (LockerException e) {
            return new Object[] { null, e.code, e.getMessage() };
        } catch (NetException e) {
            return new Object[] { null, e.code, e.getMessage() };
        }
    }

    private interface Managed {
        Object run(NetworkService service) throws LuaException;
    }

    /** For what needs attached control and the device password; {@code change} spends from the budget. */
    private Object[] manage(IComputerAccess computer, boolean change, Managed call) throws LuaException {
        return control(() -> {
            var service = NetworkService.current();
            if (service == null || service.engine() == null) {
                throw new NetException("unreachable", "the network is not available");
            }
            ProgramAccess.requireManage(service.engine(), computer.getID(), pos, "locker");
            if (change) budget.spend();
            return call.run(service);
        });
    }

    private Direction direction(String side) {
        var front = locker.getBlockState().getValue(LockerBlock.FACING);
        return switch (side) {
            case "top" -> Direction.UP;
            case "bottom" -> Direction.DOWN;
            case "front" -> front;
            case "back" -> front.getOpposite();
            case "left" -> front.getCounterClockWise();
            case "right" -> front.getClockWise();
            default -> throw new NetException("invalid", "sides are top, bottom, front, back, left and right");
        };
    }

    /** The inventory block on one side of the locker, sides as seen from its front. */
    private Container beside(String side) {
        var level = (ServerLevel) locker.getLevel();
        var at = locker.getBlockPos().relative(direction(side));
        if (!level.isLoaded(at)) throw new NetException("not_found", "the chunk on that side is not loaded");
        if (level.getBlockEntity(at) instanceof Container) {
            var found = HopperBlockEntity.getContainerAt(level, at);
            if (found != null) return found;
        }
        throw new NetException("not_found", "there is no inventory on the " + side + " of the locker");
    }

    /**
     * {@code password, owner?} (open like the name), and with attached control and the device password what the
     * owner's page shows: {@code attached, address?, ssid?, key?, slots={{slot, used, code?, keep, busy,
     * items}}}.
     */
    @Override
    protected void facts(NetworkService service, NetEngine engine, IComputerAccess computer, Map<String, Object> out) {
        if (locker.isRemoved()) return;
        if (locker.entry().attached || !dev.trunkline.mod.gui.Access.hasPassword(service, pos)) {
            out.put("password", dev.trunkline.mod.gui.Access.hasPassword(service, pos));
            var owner = locker.owner();
            var cache = service.server().getProfileCache();
            if (owner != null && cache != null) cache.get(owner).ifPresent(p -> out.put("owner", p.getName()));
        }
        if (!locker.entry().attached || !engine.hasDevicePassword(pos) || !engine.isUnlocked(computer.getID(), pos)) {
            return;
        }
        var entry = locker.entry();
        out.put("attached", true);
        var address = service.lockers().address(pos);
        if (!address.isEmpty()) out.put("address", address);
        var ssid = service.lockers().ssid(locker);
        if (!ssid.isEmpty()) out.put("ssid", ssid);
        if (!entry.hasNoKey()) out.put("key", service.lockers().key(locker));
        var slots = new ArrayList<Object>();
        for (int slot = 0; slot < LockerBook.SLOTS; slot++) {
            var row = new LinkedHashMap<String, Object>();
            row.put("slot", slot + 1);
            row.put("used", entry.book.used(slot));
            if (entry.book.used(slot)) row.put("code", entry.book.code(slot));
            row.put("keep", entry.book.keep(slot));
            row.put("busy", locker.busy(slot));
            row.put("items", List.copyOf(locker.summary(slot)));
            slots.add(row);
        }
        out.put("slots", slots);
    }

    /** A new network key, which is returned; the old one stops working. */
    @LuaFunction(mainThread = true)
    public final Object[] newKey(IComputerAccess computer) throws LuaException {
        return manage(computer, true, service -> {
            service.lockers().newKey(locker);
            return service.lockers().key(locker);
        });
    }

    /** A locker has no right to protect it from removal; its password is its owner page's. */
    @Override
    protected Set<String> controlKeys() {
        return Set.of("password");
    }

    /** {@code password}: of the owner's page; "" removes it. Needs attached control. */
    @Override
    protected Runnable control(NetworkService service, dev.trunkline.core.engine.NetEngine engine,
            IComputerAccess computer, String text, Boolean keep) {
        if (!locker.entry().attached) {
            throw new NetException("denied", "attached control is off; the owner switches it on on the Network page");
        }
        ProgramAccess.requireManage(engine, computer.getID(), pos, "locker");
        // A Lua string is bytes, one character each.
        var password = text.getBytes(StandardCharsets.ISO_8859_1);
        if (password.length > LockedPackets.MAX_PASSWORD) {
            throw new NetException("invalid", "a password is at most " + LockedPackets.MAX_PASSWORD + " bytes");
        }
        budget.spend();
        return () -> {
            service.lockers().setPassword(locker, password.length == 0 ? null : password);
            if (password.length > 0) service.engine().keepUnlocked(computer.getID(), pos);
        };
    }

    /** The Wi-Fi networks in range. */
    @LuaFunction(mainThread = true)
    public final Object[] survey(IComputerAccess computer) throws LuaException {
        return manage(computer, true, service -> {
            var out = new ArrayList<Object>();
            for (var each : service.lockers().survey(locker)) {
                if (out.size() == LockerPackets.MAX_LIST) break;
                var row = new LinkedHashMap<String, Object>();
                row.put("ssid", each.ssid());
                row.put("kind", each.kind());
                row.put("owner", each.owner());
                row.put("locked", each.locked());
                row.put("signal", each.signal());
                out.add(row);
            }
            return out;
        });
    }

    /** {@code join({ssid=, password?, kind?, owner?})}: kind and owner pick one of two of the same name. */
    @LuaFunction(mainThread = true)
    public final Object[] join(IComputerAccess computer, IArguments args) throws LuaException {
        var wanted = fields(args.getTable(0), Set.of("ssid", "password", "kind", "owner"));
        return manage(computer, true, service -> {
            var ssid = wanted.get("ssid");
            if (ssid == null) throw new NetException("invalid", "ssid is required");
            var network = service.lockers().survey(locker).stream()
                    .filter(n -> n.ssid().equals(ssid)
                            && (!wanted.containsKey("kind") || n.kind().equals(wanted.get("kind")))
                            && (!wanted.containsKey("owner") || n.owner().equals(wanted.get("owner"))))
                    .findFirst()
                    .orElseThrow(() -> new NetException("not_found", "no network of that name is in range"));
            service.lockers().join(locker, ssid, network.kind(), network.owner(),
                    wanted.getOrDefault("password", ""));
            return true;
        });
    }

    private static Map<String, String> fields(Map<?, ?> table, Set<String> known) throws LuaException {
        var out = new LinkedHashMap<String, String>();
        for (var each : table.entrySet()) {
            if (!(each.getKey() instanceof String field) || !known.contains(field)) {
                throw new LuaException("unknown field " + each.getKey());
            }
            if (!(each.getValue() instanceof String value)) throw new LuaException("bad field " + field);
            out.put(field, value);
        }
        return out;
    }

    /** Forgets the Wi-Fi network. */
    @LuaFunction(mainThread = true)
    public final Object[] leave(IComputerAccess computer) throws LuaException {
        return manage(computer, true, service -> {
            service.lockers().leave(pos);
            return true;
        });
    }

    /**
     * {@code unload(slot, side, count?)}: takes things of a slot into the inventory on that side of the locker.
     * Returns how many went; what does not fit stays.
     */
    @LuaFunction(mainThread = true)
    public final Object[] unload(IComputerAccess computer, IArguments args) throws LuaException {
        int slot = args.getInt(0);
        var side = args.getString(1);
        int count = args.optInt(2, LockerContents.ROW * 99);
        return manage(computer, true, service -> {
            if (slot < 1 || slot > LockerBook.SLOTS) {
                throw new LockerException("invalid", "a locker has slots 1 to " + LockerBook.SLOTS);
            }
            var to = beside(side);
            return locker.unload(slot - 1, to, direction(side).getOpposite(), count);
        });
    }

    private static int slot(IArguments args) throws LuaException {
        int slot = args.getInt(0);
        if (slot < 1 || slot > LockerBook.SLOTS) {
            throw new LockerException("invalid", "a locker has slots 1 to " + LockerBook.SLOTS);
        }
        return slot - 1;
    }

    @LuaFunction(mainThread = true)
    public final Object[] slots() throws LuaException {
        return control(() -> {
            var book = locker.entry().book;
            var out = new ArrayList<Object>();
            for (int slot = 0; slot < LockerBook.SLOTS; slot++) {
                var row = new LinkedHashMap<String, Object>();
                row.put("slot", slot + 1);
                row.put("used", book.used(slot));
                row.put("keep", book.keep(slot));
                row.put("items", List.copyOf(locker.summary(slot)));
                out.add(row);
            }
            return out;
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] setCode(IArguments args) throws LuaException {
        return control(() -> {
            var wanted = args.get(1);
            if (wanted != null && !(wanted instanceof String)) {
                throw new LockerException("invalid", "a code is 4 digits, as text");
            }
            return locker.setCode(slot(args), (String) wanted);
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] clearCode(IArguments args) throws LuaException {
        return control(() -> {
            locker.clearCode(slot(args));
            return true;
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] keepCode(IArguments args) throws LuaException {
        return control(() -> {
            locker.keepCode(slot(args), args.getBoolean(1));
            return true;
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] find(IArguments args) throws LuaException {
        return control(() -> {
            int found = locker.entry().book.find(args.getString(0));
            return found < 0 ? null : found + 1;
        });
    }

    /** {@code load(slot, from, fromSlot, count?)}: from an inventory attached to the same computer. */
    @LuaFunction(mainThread = true)
    public final Object[] load(IComputerAccess computer, IArguments args) throws LuaException {
        return control(() -> {
            int slot = slot(args);
            var from = inventory(computer.getAvailablePeripheral(args.getString(1)));
            int fromSlot = args.getInt(2) - 1;
            return locker.load(slot, from, fromSlot, args.optInt(3, 64));
        });
    }

    private static Container inventory(IPeripheral peripheral) {
        if (peripheral != null) {
            var target = peripheral.getTarget();
            if (target instanceof BlockEntity entity && entity.getLevel() != null) {
                var found = HopperBlockEntity.getContainerAt(entity.getLevel(), entity.getBlockPos());
                if (found != null) return found;
            }
            if (target instanceof Container container) return container;
        }
        throw new LockerException("not_found", "no such inventory is attached");
    }
}
