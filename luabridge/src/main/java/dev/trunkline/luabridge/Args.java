package dev.trunkline.luabridge;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dev.trunkline.core.engine.NetException;
import java.nio.ByteBuffer;

/** Strict argument handling: wrong types are Lua errors, unacceptable values are {@code nil, code, message}. */
final class Args {
    private Args() {
    }

    interface Body {
        Object[] run() throws LuaException;
    }

    /** Runs an operation, turning expected failures into the contract's return values. */
    static Object[] reply(Body body) throws LuaException {
        try {
            return body.run();
        } catch (NetException e) {
            return new Object[] { null, e.code, e.getMessage() };
        } catch (IllegalArgumentException e) {
            return new Object[] { null, "invalid", e.getMessage() == null ? "invalid value" : e.getMessage() };
        }
    }

    static void atMost(IArguments args, int count) throws LuaException {
        for (int i = count; i < args.count(); i++) {
            if (args.get(i) != null) throw new LuaException("too many arguments (at most " + count + ")");
        }
    }

    static boolean absent(IArguments args, int index) throws LuaException {
        return index >= args.count() || args.get(index) == null;
    }

    static int integer(IArguments args, int index) throws LuaException {
        double value = args.getDouble(index);
        if (value != Math.rint(value) || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new LuaException("bad argument #" + (index + 1) + " (integer expected)");
        }
        return (int) value;
    }

    static int optInteger(IArguments args, int index, int fallback) throws LuaException {
        return absent(args, index) ? fallback : integer(args, index);
    }

    static byte[] bytes(IArguments args, int index) throws LuaException {
        ByteBuffer buffer = args.getBytes(index);
        var out = new byte[buffer.remaining()];
        buffer.duplicate().get(out);
        return out;
    }
}
