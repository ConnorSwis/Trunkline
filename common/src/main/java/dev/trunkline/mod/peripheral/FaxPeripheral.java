package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.LuaValues;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.DeviceGrants;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.fax.FaxBlockEntity;
import dev.trunkline.mod.fax.FaxEvents;
import dev.trunkline.mod.fax.FaxPrograms;
import dev.trunkline.mod.fax.FaxScreens;
import dev.trunkline.mod.net.NetworkService;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A fax machine. A computer may do what the machine's owner ticked for it on the machine's screen: send,
 * receive, read, administer. The owner's password ({@code unlock}) counts as administer only, so a password
 * never opens anyone's faxes. Failures are {@code nil, code, message}.
 */
final class FaxPeripheral extends StationPeripheral implements FaxEvents {
    private final FaxBlockEntity fax;
    private final Set<IComputerAccess> attached = ConcurrentHashMap.newKeySet();
    private final ProgramAccess budget = new ProgramAccess();

    FaxPeripheral(DeviceBlockEntity entity) {
        super(entity);
        this.fax = (FaxBlockEntity) entity;
    }

    @Override
    public void attach(IComputerAccess computer) {
        super.attach(computer);
        attached.add(computer);
    }

    @Override
    public void detach(IComputerAccess computer) {
        super.detach(computer);
        attached.remove(computer);
    }

    @Override
    public void queue(int rights, String event, Object... arguments) {
        for (var computer : attached) {
            if ((fax.grants().mask(computer.getID()) & rights) == 0) continue;
            try {
                var out = new Object[arguments.length + 1];
                out[0] = computer.getAttachmentName();
                System.arraycopy(arguments, 0, out, 1, arguments.length);
                computer.queueEvent(event, LuaValues.freshAll(out));
            } catch (RuntimeException e) {
                // Detached meanwhile.
                attached.remove(computer);
            }
        }
    }

    /** A reset is administration: the right <b>admin</b>, or the owner's password. */
    @Override
    protected void requireReset(NetEngine engine, IComputerAccess computer) {
        if (!fax.grants().has(computer.getID(), DeviceGrants.ADMIN) && !engine.isUnlocked(computer.getID(), pos)) {
            throw new NetException("denied", "the machine's owner has not given this computer that right");
        }
    }

    private interface Work {
        Object run(FaxPrograms programs, NetworkService service);
    }

    /** Runs {@code work} for a computer which has {@code right}. */
    private Object[] may(IComputerAccess computer, int right, Work work) throws LuaException {
        return reply((service, engine) -> {
            if (fax.isRemoved()) throw new NetException("not_found", "the fax machine is gone");
            boolean allowed = fax.grants().has(computer.getID(), right)
                    || right == DeviceGrants.ADMIN && engine.isUnlocked(computer.getID(), pos);
            if (!allowed) {
                throw new NetException("denied", "the machine's owner has not given this computer that right");
            }
            return one(work.run(new FaxPrograms(service, pos, fax), service));
        });
    }

    /**
     * {@code number?, registered, grants={send,receive,read,admin}}, for a computer which may receive also
     * {@code paper, ink, outputFree, stored, unacked, capacity}, and for one which may administer also
     * {@code signup, autoPrint, knownOnly}. A right the owner gave counts as ever; a computer with none needs the
     * password, if there is one.
     */
    @Override
    protected void facts(NetworkService service, NetEngine engine, IComputerAccess computer, Map<String, Object> out) {
        int mask = fax.grants().mask(computer.getID());
        if (mask == 0 && !mayLook(engine, computer)) return;
        var host = engine.phones().hostId(pos);
        var config = engine.phones().config(host);
        if (config != null) out.put("number", config.number());
        out.put("registered", engine.phones().status(host).registered());
        var programs = new FaxPrograms(service, pos, fax);
        programs.state(out, (mask & DeviceGrants.RECEIVE) != 0);
        var document = programs.document();
        if (document != null) out.put("document", document);
        boolean admin = (mask & DeviceGrants.ADMIN) != 0 || engine.isUnlocked(computer.getID(), pos);
        if (admin) {
            var signup = FaxScreens.signupState(pos);
            if (!signup.isEmpty()) out.put("signup", signup);
            out.putAll(programs.settings(Map.of()));
        }
        out.put("grants", Map.of("send", (mask & DeviceGrants.SEND) != 0,
                "receive", (mask & DeviceGrants.RECEIVE) != 0, "read", (mask & DeviceGrants.READ) != 0,
                "admin", admin));
    }

    @Override
    protected java.util.Set<String> keys() {
        return java.util.Set.of("registration", "autoPrint", "knownOnly");
    }

    /** {@code registration} as a phone's; {@code autoPrint} and {@code knownOnly} are true or false. */
    @Override
    protected Setting settings(Map<?, ?> table) throws LuaException {
        boolean registers = table.containsKey("registration");
        var wanted = registers ? PhonePeripheral.wanted(table.get("registration")) : null;
        var options = new LinkedHashMap<String, Object>();
        for (var field : java.util.List.of("autoPrint", "knownOnly")) {
            if (table.containsKey(field)) options.put(field, bool(table, field));
        }
        return (service, engine, computer) -> {
            if (!registers && options.isEmpty()) return () -> {
            };
            requireAdmin(engine, computer);
            var config = PhonePeripheral.config(wanted);
            return () -> {
                if (registers) engine.phones().configure(engine.phones().hostId(pos), config);
                if (!options.isEmpty()) new FaxPrograms(service, pos, fax).settings(options);
            };
        };
    }

    private void requireAdmin(NetEngine engine, IComputerAccess computer) {
        if (fax.isRemoved()) throw new NetException("not_found", "the fax machine is gone");
        if (!fax.grants().has(computer.getID(), DeviceGrants.ADMIN) && !engine.isUnlocked(computer.getID(), pos)) {
            throw new NetException("denied", "the machine's owner has not given this computer that right");
        }
    }

    /** The rights of this computer; with the password also which computers hold which. */
    @Override
    protected Map<String, Object> accessTable(NetworkService service, NetEngine engine, IComputerAccess computer) {
        var out = super.accessTable(service, engine, computer);
        out.put("rights", rightNames(fax.grants().mask(computer.getID())));
        if (engine.hasDevicePassword(pos) && engine.isUnlocked(computer.getID(), pos)) {
            var computers = new java.util.ArrayList<Object>();
            fax.grants().all().forEach((id, mask) -> {
                var row = new LinkedHashMap<String, Object>();
                row.put("computer", id);
                row.put("rights", rightNames(mask));
                computers.add(row);
            });
            out.put("computers", computers);
        }
        return out;
    }

    private static java.util.List<String> rightNames(int mask) {
        var out = new java.util.ArrayList<String>();
        if ((mask & DeviceGrants.ADMIN) != 0) out.add("admin");
        if ((mask & DeviceGrants.READ) != 0) out.add("read");
        if ((mask & DeviceGrants.RECEIVE) != 0) out.add("receive");
        if ((mask & DeviceGrants.SEND) != 0) out.add("send");
        return out;
    }

    @Override
    protected NetException requestRefusal() {
        return new NetException("invalid", "the rights of a fax machine are ticked on its screen");
    }

    /** Takes every right of that computer away: a program can only look, and take away. */
    @Override
    protected void removeComputer(NetworkService service, NetEngine engine, IComputerAccess computer, int other) {
        if (fax.isRemoved()) throw new NetException("not_found", "the fax machine is gone");
        ProgramAccess.requireManage(engine, computer.getID(), pos, "fax machine");
        budget.spend();
        if (!fax.grants().all().containsKey(other)) {
            throw new NetException("not_found", "that computer has no rights here");
        }
        fax.setGrant(other, 0);
    }

    @LuaFunction(mainThread = true)
    public final Object[] send(IComputerAccess computer, IArguments args) throws LuaException {
        var message = args.getTable(0);
        return may(computer, DeviceGrants.SEND, (programs, service) -> programs.send(message));
    }

    @LuaFunction(mainThread = true)
    public final Object[] sendStatus(IComputerAccess computer, String idOrRef) throws LuaException {
        return may(computer, DeviceGrants.SEND, (programs, service) -> programs.status(idOrRef));
    }

    @LuaFunction(mainThread = true)
    public final Object[] sent(IComputerAccess computer) throws LuaException {
        return may(computer, DeviceGrants.SEND, (programs, service) -> programs.sent());
    }

    @LuaFunction(mainThread = true)
    public final Object[] inbox(IComputerAccess computer, IArguments args) throws LuaException {
        Map<?, ?> options = args.optTable(0, Map.of());
        return may(computer, DeviceGrants.RECEIVE, (programs, service) -> programs.inbox(options));
    }

    @LuaFunction(mainThread = true)
    public final Object[] read(IComputerAccess computer, int seq, Optional<Integer> page) throws LuaException {
        return may(computer, DeviceGrants.READ, (programs, service) -> programs.read(seq, page.orElse(1)));
    }

    @LuaFunction(mainThread = true)
    public final Object[] ack(IComputerAccess computer, int seq) throws LuaException {
        return may(computer, DeviceGrants.RECEIVE, (programs, service) -> {
            programs.ack(seq);
            return true;
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] print(IComputerAccess computer, int seq) throws LuaException {
        return may(computer, DeviceGrants.RECEIVE, (programs, service) -> {
            programs.print(seq);
            return true;
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] delete(IComputerAccess computer, int seq) throws LuaException {
        return may(computer, DeviceGrants.ADMIN, (programs, service) -> {
            programs.delete(seq);
            return true;
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] block(IComputerAccess computer, String number) throws LuaException {
        return may(computer, DeviceGrants.ADMIN, (programs, service) -> {
            programs.block(number);
            return true;
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] unblock(IComputerAccess computer, String number) throws LuaException {
        return may(computer, DeviceGrants.ADMIN, (programs, service) -> {
            programs.unblock(number);
            return true;
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] contacts(IComputerAccess computer) throws LuaException {
        return may(computer, DeviceGrants.ADMIN, (programs, service) -> programs.contacts());
    }

    @LuaFunction(mainThread = true)
    public final Object[] saveContact(IComputerAccess computer, String name, String number) throws LuaException {
        return may(computer, DeviceGrants.ADMIN, (programs, service) -> {
            programs.saveContact(name, number);
            return true;
        });
    }

    @LuaFunction(mainThread = true)
    public final Object[] deleteContact(IComputerAccess computer, String name) throws LuaException {
        return may(computer, DeviceGrants.ADMIN, (programs, service) -> {
            programs.deleteContact(name);
            return true;
        });
    }

    /** {@code sendDocument(number)}: what lies in the slot, as the screen's Send does. */
    @LuaFunction(mainThread = true)
    public final Object[] sendDocument(IComputerAccess computer, String to) throws LuaException {
        return may(computer, DeviceGrants.SEND, (programs, service) -> {
            budget.spend();
            return programs.sendDocument(to);
        });
    }

    /** Gets the machine a number from {@code exchange}; {@code info} tells what came of it. */
    @LuaFunction(mainThread = true)
    public final Object[] signUp(IComputerAccess computer, String exchange) throws LuaException {
        return may(computer, DeviceGrants.ADMIN, (programs, service) -> {
            budget.spend();
            var phones = service.engine().phones();
            FaxScreens.signUp(service, service.server(), pos, phones.hostId(pos), exchange);
            return true;
        });
    }

    /** The numbers whose faxes are refused. */
    @LuaFunction(mainThread = true)
    public final Object[] blocked(IComputerAccess computer) throws LuaException {
        return may(computer, DeviceGrants.ADMIN, (programs, service) -> programs.blocked());
    }
}
