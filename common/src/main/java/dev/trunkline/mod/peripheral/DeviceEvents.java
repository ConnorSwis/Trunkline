package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.NotAttachedException;
import dev.trunkline.core.LuaValues;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Function;

/**
 * The events a device queues on its computers: listens while a computer is attached, and tells only those which
 * have unlocked the device. Events are disposable; what happened can be read again.
 *
 * <p>Owner: carrier.
 */
final class DeviceEvents {
    private final Set<IComputerAccess> computers = new CopyOnWriteArraySet<>();
    private final List<AutoCloseable> listening = new ArrayList<>();
    private NetEngine engine;

    /** {@code listen} is called under the engine lock and returns what to close. */
    synchronized void attach(IComputerAccess computer, Function<NetEngine, List<AutoCloseable>> listen) {
        computers.add(computer);
        var service = NetworkService.current();
        if (service == null || service.engine() == null || service.engine() == engine) return;
        close();
        engine = service.engine();
        var current = engine;
        current.locked(() -> listening.addAll(listen.apply(current)));
    }

    boolean isEmpty() {
        return computers.isEmpty();
    }

    /**
     * The attached computers which hear of this device's changes: {@code true} for those which manage it or hold
     * a right, {@code false} for those which have a managed router's home password only.
     */
    Map<IComputerAccess, Boolean> listeners(NetEngine engine, NodePos pos) {
        var out = new LinkedHashMap<IComputerAccess, Boolean>();
        for (var computer : computers) {
            if (listens(engine, computer.getID(), pos)) out.put(computer, true);
            else if (engine.isHomeUnlocked(computer.getID(), pos)) out.put(computer, false);
        }
        return out;
    }

    synchronized void detach(IComputerAccess computer) {
        computers.remove(computer);
        if (computers.isEmpty()) close();
    }

    private void close() {
        if (engine != null) {
            engine.locked(() -> {
                for (var subscription : listening) {
                    try {
                        subscription.close();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
                return null;
            });
        }
        listening.clear();
        engine = null;
    }

    /** Whether the computer has unlocked the device, or its owner has given it rights there. */
    private static boolean listens(NetEngine engine, int computer, NodePos pos) {
        if (engine.isUnlocked(computer, pos)) return true;
        return engine.locked(() -> {
            var id = engine.deviceId(pos);
            return id != null && !engine.rights().of(id, computer).isEmpty();
        });
    }

    /** Only queues, so that it may be called under the engine lock. The first argument is the peripheral's name. */
    void send(NetEngine engine, NodePos pos, String event, Object... values) {
        for (var computer : computers) {
            if (listens(engine, computer.getID(), pos)) queueEvent(computer, event, values);
        }
    }

    /** Queues an event for one computer. */
    static void queueEvent(IComputerAccess computer, String event, Object... values) {
        try {
            var arguments = new Object[values.length + 1];
            arguments[0] = computer.getAttachmentName();
            System.arraycopy(values, 0, arguments, 1, values.length);
            computer.queueEvent(event, LuaValues.freshAll(arguments));
        } catch (NotAttachedException ignored) {
            // It detaches right now.
        }
    }
}
