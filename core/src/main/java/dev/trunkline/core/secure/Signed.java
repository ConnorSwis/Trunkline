package dev.trunkline.core.secure;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.security.Crypto;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Signed statements (docs/protocols/secure.md):
 * {@code b64url(payload).b64url(certificate).b64url(signature)}.
 */
public final class Signed {
    public static final int MAX_TOKEN = 4096;
    /** No statement lasts longer than the longest the contract allows (an endorsement). */
    public static final long MAX_LIFE_MILLIS = 90L * 24 * 3600 * 1000;
    /** Endorsements outlive site certificates, so theirs must have been in date when they were signed. */
    public static final String ENDORSE = "endorse";

    private Signed() {
    }

    public record Verified(Map<String, Object> payload, String issuer) {
    }

    /**
     * Signs {@code payload} for one purpose. {@code iss} is taken from the payload, or is the certificate's host
     * (a wildcard certificate needs it in the payload); {@code iat} and {@code exp} are set here.
     */
    public static String sign(byte[] siteSeed, byte[] certificate, String purpose, Map<?, ?> payload, long now,
            long lifeMillis) {
        checkPurpose(purpose);
        if (siteSeed.length != 32) throw new NetException("invalid", "private key must be 32 bytes");
        if (lifeMillis < 1 || lifeMillis > MAX_LIFE_MILLIS) throw new NetException("invalid", "lasts at most 90 days");
        var info = SiteCert.read(certificate);
        if (now / 1000 < info.notBefore() / 1000 || now > info.notAfter()) {
            throw new NetException("expired", "certificate is out of date");
        }
        var body = new LinkedHashMap<String, Object>();
        for (var entry : payload.entrySet()) body.put(String.valueOf(entry.getKey()), entry.getValue());
        var issuer = body.getOrDefault("iss", info.name());
        if (!(issuer instanceof String host) || host.startsWith("*") || !SiteCert.covers(info.name(), host)) {
            throw new NetException("invalid", "iss must be a host of the certificate");
        }
        body.put("iss", issuer);
        body.put("iat", now);
        body.put("exp", now + lifeMillis);
        byte[] bytes;
        try {
            bytes = Json.writeBytes(body);
        } catch (Json.JsonException e) {
            throw new NetException("invalid", "payload cannot be signed: " + e.getMessage());
        }
        var signature = Crypto.ed25519Sign(siteSeed, message(purpose, bytes));
        if (!Crypto.ed25519Verify(info.sitePublic(), message(purpose, bytes), signature)) {
            throw new NetException("invalid", "key does not belong to the certificate");
        }
        var encoder = Base64.getUrlEncoder().withoutPadding();
        var token = encoder.encodeToString(bytes) + "." + encoder.encodeToString(certificate) + "."
                + encoder.encodeToString(signature);
        if (token.length() > MAX_TOKEN) throw new NetException("too_large", "signed statement too long");
        return token;
    }

    /** Who says they signed it, so that their owner key can be looked up. Nothing is verified. */
    public static String issuer(String token) {
        return issuerOf(payload(part(split(token)[0])));
    }

    /** The payload and issuer, or {@code untrusted}, {@code expired} or {@code invalid}. */
    public static Verified verify(String token, String purpose, byte[] ownerPublic, long now) {
        checkPurpose(purpose);
        var parts = split(token);
        var bytes = part(parts[0]);
        var certificate = part(parts[1]);
        var signature = part(parts[2]);
        var payload = payload(bytes);
        var issuer = issuerOf(payload);
        if (!(payload.get("iat") instanceof Long issued) || !(payload.get("exp") instanceof Long expires)
                || issued < 0 || expires <= issued || expires - issued > MAX_LIFE_MILLIS) {
            throw new NetException("invalid", "bad times");
        }
        // Certificates hold whole seconds.
        long at = purpose.equals(ENDORSE) ? issued / 1000 * 1000 : now;
        var info = SiteCert.check(certificate, ownerPublic, issuer, at);
        if (issued / 1000 < info.notBefore() / 1000 || issued > info.notAfter()) {
            throw new NetException("untrusted", "signed outside the life of the certificate");
        }
        if (!Crypto.ed25519Verify(info.sitePublic(), message(purpose, bytes), signature)) {
            throw new NetException("untrusted", "bad signature");
        }
        if (now > expires) throw new NetException("expired", "statement is out of date");
        if (issued > now) throw new NetException("untrusted", "signed in the future");
        return new Verified(payload, issuer);
    }

    private static void checkPurpose(String purpose) {
        if (purpose == null || !purpose.matches("[a-z0-9_-]{1,32}")) throw new NetException("invalid", "bad purpose");
    }

    private static byte[] message(String purpose, byte[] payload) {
        var out = new ByteArrayOutputStream();
        out.writeBytes(("trunkline-signed-v1\n" + purpose + "\n").getBytes(StandardCharsets.UTF_8));
        out.writeBytes(payload);
        return out.toByteArray();
    }

    private static String[] split(String token) {
        if (token == null || token.length() > MAX_TOKEN) throw new NetException("invalid", "not a signed statement");
        var parts = token.split("\\.", -1);
        if (parts.length != 3) throw new NetException("invalid", "not a signed statement");
        return parts;
    }

    /** Strict: only the one canonical spelling of the bytes is accepted. */
    private static byte[] part(String text) {
        try {
            var bytes = Base64.getUrlDecoder().decode(text);
            if (bytes.length > 0 && Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(text)) return bytes;
        } catch (IllegalArgumentException ignored) {
            // reported below
        }
        throw new NetException("invalid", "not a signed statement");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> payload(byte[] bytes) {
        try {
            if (Json.parse(bytes, MAX_TOKEN) instanceof Map<?, ?> map) return (Map<String, Object>) map;
        } catch (Json.JsonException ignored) {
            // reported below
        }
        throw new NetException("invalid", "not a signed statement");
    }

    private static String issuerOf(Map<String, Object> payload) {
        if (payload.get("iss") instanceof String host && !host.startsWith("*") && SiteCert.isSiteName(host)) return host;
        throw new NetException("invalid", "no issuer");
    }
}
