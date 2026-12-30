package dev.trunkline.testing;

import dan200.computercraft.api.filesystem.WritableMount;
import dan200.computercraft.api.lua.ILuaAPI;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IPeripheral;
import dan200.computercraft.core.ComputerContext;
import dan200.computercraft.core.computer.Computer;
import dan200.computercraft.core.computer.ComputerEnvironment;
import dan200.computercraft.core.computer.ComputerSide;
import dan200.computercraft.core.terminal.Terminal;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One computer in a {@link LuaWorld}. Lua reports back through the {@code harness} global:
 * {@code harness.put(key, value)}.
 */
public final class LuaNode {
    private final Terminal terminal;
    private final Harness harness = new Harness();
    private final Computer computer;
    private final WritableMount disk;
    private boolean hasProgram;

    LuaNode(ComputerContext context, ComputerEnvironment environment, WritableMount disk, int id) {
        this(context, environment, disk, id, new Terminal(51, 19, true));
    }

    LuaNode(ComputerContext context, ComputerEnvironment environment, WritableMount disk, int id, Terminal terminal) {
        this.terminal = terminal;
        this.disk = disk;
        computer = new Computer(context, environment, terminal, id);
        computer.addApi(harness);
    }

    /** Adds a Lua global. Must be called before the computer is turned on. */
    public LuaNode addApi(ILuaAPI api) {
        computer.addApi(api);
        return this;
    }

    public LuaNode setPeripheral(ComputerSide side, IPeripheral peripheral) {
        computer.getEnvironment().setPeripheral(side, peripheral);
        return this;
    }

    /** Sets the startup program. An error in it fails the test; returning normally marks the node done. */
    public LuaNode run(String program) {
        LuaWorld.write(disk, "startup.lua", """
                local ok, err = pcall(function()
                %s
                end)
                if ok then harness.done() else harness.fail(tostring(err)) end
                """.formatted(program));
        hasProgram = true;
        return this;
    }

    public Computer computer() {
        return computer;
    }

    public WritableMount disk() {
        return disk;
    }

    public Map<String, Object> values() {
        return Collections.unmodifiableMap(harness.values);
    }

    /** The value Lua stored with {@code harness.put}, or {@code null}. */
    public Object value(String key) {
        return harness.values.get(key);
    }

    boolean hasProgram() {
        return hasProgram;
    }

    public boolean isDone() {
        return harness.done;
    }

    public String failure() {
        return harness.failure;
    }

    public String screen() {
        var out = new StringBuilder();
        for (var y = 0; y < terminal.getHeight(); y++) out.append(terminal.getLine(y)).append('\n');
        return out.toString();
    }

    /** The Java side of the {@code harness} global. Methods are called on computer threads. */
    public static final class Harness implements ILuaAPI {
        final Map<String, Object> values = new ConcurrentHashMap<>();
        volatile boolean done;
        volatile String failure;

        @Override
        public String[] getNames() {
            return new String[] { "harness" };
        }

        @LuaFunction
        public final void put(String key, Object value) {
            if (value == null) values.remove(key);
            else values.put(key, value);
            // A suite is reported when all its cases have run: this shows that it moves.
            if (key.startsWith("case") && value != null) System.out.println("lua case: " + value);
        }

        @LuaFunction
        public final void done() {
            done = true;
        }

        @LuaFunction
        public final void fail(String message) {
            failure = message;
        }
    }
}
