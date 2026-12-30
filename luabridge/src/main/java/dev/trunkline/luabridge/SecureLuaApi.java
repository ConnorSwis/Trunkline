package dev.trunkline.luabridge;

import static dev.trunkline.luabridge.Args.atMost;
import static dev.trunkline.luabridge.Args.bytes;
import static dev.trunkline.luabridge.Args.integer;
import static dev.trunkline.luabridge.Args.reply;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dev.trunkline.core.LuaValues;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.secure.SecureStream;
import dev.trunkline.core.secure.SiteCert;
import dev.trunkline.core.secure.Signed;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * The {@code trunkline.secure} table (docs/protocols/secure.md). Keys, certificates and data
 * are byte strings; payloads cross as JSON text. Nothing here blocks or holds the engine lock while it computes.
 */
public final class SecureLuaApi {
    private static final double DAY = 24 * 3600 * 1000.0;
    private final HostStack host;

    SecureLuaApi(HostStack host) {
        this.host = host;
    }

    private static Object[] one(Object value) {
        return new Object[] { LuaValues.fresh(value) };
    }

    private static String text(IArguments args, int index) throws LuaException {
        return new String(bytes(args, index), StandardCharsets.UTF_8);
    }

    @LuaFunction
    public final Object[] issue(IArguments args) throws LuaException {
        atMost(args, 4);
        var ownerSeed = bytes(args, 0);
        var sitePublic = bytes(args, 1);
        var name = text(args, 2);
        double days = args.getFiniteDouble(3);
        return reply(() -> {
            if (!(days > 0 && days <= 30)) throw new NetException("invalid", "a certificate lasts at most 30 days");
            long now = System.currentTimeMillis() / 1000 * 1000;
            long life = Math.max(1, (long) (days * DAY));
            return one(SiteCert.issue(ownerSeed, sitePublic, name, now, now + life));
        });
    }

    @LuaFunction
    public final Object[] verify(IArguments args) throws LuaException {
        atMost(args, 3);
        var der = bytes(args, 0);
        var owner = bytes(args, 1);
        var name = text(args, 2);
        return reply(() -> one(SiteCert.verify(der, owner, name, System.currentTimeMillis())));
    }

    @LuaFunction
    public final Object[] client(IArguments args) throws LuaException {
        atMost(args, 3);
        int sid = integer(args, 0);
        var name = text(args, 1);
        var owner = bytes(args, 2);
        return reply(() -> {
            host.secureClient(sid, name, owner);
            return one(true);
        });
    }

    /**
     * {@code (sid, certificate, siteSeed)}, or {@code (sid, {{certificate=, key=}, ...})}: several certificates, of
     * which the one for the name the client asks for is used.
     */
    @LuaFunction
    public final Object[] server(IArguments args) throws LuaException {
        atMost(args, 3);
        int sid = integer(args, 0);
        if (args.count() > 1 && args.get(1) instanceof Map<?, ?> list) {
            var certificates = new ByteArrayOutputStream();
            var seeds = new ByteArrayOutputStream();
            return reply(() -> {
                if (list.isEmpty() || list.size() > SecureStream.MAX_CERTIFICATES) {
                    throw new NetException("limit", "1 to " + SecureStream.MAX_CERTIFICATES + " certificates");
                }
                for (int i = 1; i <= list.size(); i++) {
                    if (!(list.get((double) i) instanceof Map<?, ?> entry)
                            || !(entry.get("certificate") instanceof String certificate)
                            || !(entry.get("key") instanceof String key) || key.length() != 32) {
                        throw new NetException("invalid", "a list of {certificate, key}");
                    }
                    // Lua strings are bytes: each character is one of them.
                    certificates.writeBytes(certificate.getBytes(StandardCharsets.ISO_8859_1));
                    seeds.writeBytes(key.getBytes(StandardCharsets.ISO_8859_1));
                }
                host.secureServer(sid, certificates.toByteArray(), seeds.toByteArray());
                return one(true);
            });
        }
        var der = bytes(args, 1);
        var seed = bytes(args, 2);
        return reply(() -> {
            host.secureServer(sid, der, seed);
            return one(true);
        });
    }

    /** {@code (der) -> {name, notBefore, expires}}: what a certificate says, without trusting it. */
    @LuaFunction
    public final Object[] info(IArguments args) throws LuaException {
        atMost(args, 1);
        var der = bytes(args, 0);
        return reply(() -> {
            var info = SiteCert.read(der);
            return one(Map.of("name", info.name(), "notBefore", (double) info.notBefore(),
                    "expires", (double) info.notAfter()));
        });
    }

    /** {@code (siteSeed, der, purpose, payloadJson, seconds) -> token}. */
    @LuaFunction
    public final Object[] sign(IArguments args) throws LuaException {
        atMost(args, 5);
        var seed = bytes(args, 0);
        var der = bytes(args, 1);
        var purpose = text(args, 2);
        var payload = bytes(args, 3);
        double seconds = args.getFiniteDouble(4);
        return reply(() -> {
            Object value;
            try {
                value = Json.parse(payload, Signed.MAX_TOKEN);
            } catch (Json.JsonException e) {
                throw new NetException("invalid", "payload cannot be signed: " + e.getMessage());
            }
            if (!(value instanceof Map<?, ?> map)) throw new NetException("invalid", "payload must be a table with names");
            long life = seconds > 0 && seconds <= Signed.MAX_LIFE_MILLIS / 1000.0 ? Math.max(1, (long) (seconds * 1000)) : 0;
            return one(Signed.sign(seed, der, purpose, map, System.currentTimeMillis(), life));
        });
    }

    /** {@code (token) -> issuer}: unverified, to learn whose owner key to fetch. */
    @LuaFunction
    public final Object[] tokenIssuer(IArguments args) throws LuaException {
        atMost(args, 1);
        var token = text(args, 0);
        return reply(() -> one(Signed.issuer(token)));
    }

    /** {@code (token, purpose, ownerPublic) -> payloadJson, issuer}. */
    @LuaFunction
    public final Object[] verifySigned(IArguments args) throws LuaException {
        atMost(args, 3);
        var token = text(args, 0);
        var purpose = text(args, 1);
        var owner = bytes(args, 2);
        return reply(() -> {
            var verified = Signed.verify(token, purpose, owner, System.currentTimeMillis());
            return new Object[] { Json.writeBytes(verified.payload()), verified.issuer() };
        });
    }
}
