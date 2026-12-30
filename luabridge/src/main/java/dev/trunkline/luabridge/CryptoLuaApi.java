package dev.trunkline.luabridge;

import static dev.trunkline.luabridge.Args.atMost;
import static dev.trunkline.luabridge.Args.bytes;
import static dev.trunkline.luabridge.Args.integer;
import static dev.trunkline.luabridge.Args.reply;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.security.Crypto;

/** The {@code trunkline.crypto} table. Byte strings in, byte strings out. */
public final class CryptoLuaApi {
    private final NetEngine engine;
    private final int computerId;

    CryptoLuaApi(NetEngine engine, int computerId) {
        this.engine = engine;
        this.computerId = computerId;
    }

    private static Object[] one(Object value) {
        return new Object[] { value };
    }

    @LuaFunction
    public final Object[] randomBytes(IArguments args) throws LuaException {
        atMost(args, 1);
        int count = integer(args, 0);
        return reply(() -> one(Crypto.randomBytes(count)));
    }

    @LuaFunction
    public final Object[] sha256(IArguments args) throws LuaException {
        atMost(args, 1);
        return one(Crypto.sha256(bytes(args, 0)));
    }

    @LuaFunction
    public final Object[] hmacSha256(IArguments args) throws LuaException {
        atMost(args, 2);
        return one(Crypto.hmacSha256(bytes(args, 0), bytes(args, 1)));
    }

    @LuaFunction
    public final Object[] equals(IArguments args) throws LuaException {
        atMost(args, 2);
        return one(Crypto.equals(bytes(args, 0), bytes(args, 1)));
    }

    @LuaFunction
    public final Object[] passwordHash(IArguments args) throws LuaException {
        atMost(args, 3);
        var password = bytes(args, 0);
        var salt = bytes(args, 1);
        int iterations = integer(args, 2);
        return reply(() -> {
            if (password.length > 1024 || salt.length > 1024) throw new NetException("too_large", "password or salt too long");
            if (iterations < 1 || iterations > Crypto.MAX_ITERATIONS) throw new NetException("invalid", "invalid iteration count");
            if (!engine.consumeHashBudget(computerId, iterations)) {
                throw new NetException("rate_limited", "too much password hashing, wait a few seconds");
            }
            return one(Crypto.passwordHash(password, salt, iterations));
        });
    }

    @LuaFunction
    public final Object[] toHex(IArguments args) throws LuaException {
        atMost(args, 1);
        return one(Crypto.toHex(bytes(args, 0)));
    }

    @LuaFunction
    public final Object[] fromHex(IArguments args) throws LuaException {
        atMost(args, 1);
        var hex = args.getString(0);
        return reply(() -> one(Crypto.fromHex(hex)));
    }

    @LuaFunction
    public final Object[] ed25519KeyPair(IArguments args) throws LuaException {
        atMost(args, 0);
        var pair = Crypto.ed25519KeyPair();
        return new Object[] { pair.privateSeed(), pair.publicKey() };
    }

    @LuaFunction
    public final Object[] ed25519Sign(IArguments args) throws LuaException {
        atMost(args, 2);
        var seed = bytes(args, 0);
        var message = bytes(args, 1);
        return reply(() -> one(Crypto.ed25519Sign(seed, message)));
    }

    @LuaFunction
    public final Object[] ed25519Verify(IArguments args) throws LuaException {
        atMost(args, 3);
        return one(Crypto.ed25519Verify(bytes(args, 0), bytes(args, 1), bytes(args, 2)));
    }
}
