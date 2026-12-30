package dev.trunkline.core.relay;

import dev.trunkline.core.locker.LockerKey;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;

/**
 * The key of a relay and the proof a program has it: HMAC-SHA256(key, "trunkline-relay-v1", "call" or "reply",
 * nonce, body), the parts joined by newlines.
 */
public final class RelayKey {
    private RelayKey() {
    }

    public static String generate() {
        return LockerKey.generate();
    }

    public static String proof(String key, String kind, String nonce, String body) {
        var signed = String.join("\n", "trunkline-relay-v1", kind, nonce, body);
        return Crypto.toHex(Crypto.hmacSha256(key.getBytes(StandardCharsets.UTF_8),
                signed.getBytes(StandardCharsets.UTF_8)));
    }

    public static boolean proves(String key, String kind, String nonce, String body, String proof) {
        return !key.isEmpty() && Crypto.equals(proof(key, kind, nonce, body).getBytes(StandardCharsets.UTF_8),
                proof.getBytes(StandardCharsets.UTF_8));
    }
}
