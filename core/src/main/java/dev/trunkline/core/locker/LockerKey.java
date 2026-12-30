package dev.trunkline.core.locker;

import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

/**
 * The key a program proves it has, without sending it: proof = HMAC-SHA256(key, "trunkline-locker-v1", "call" or
 * "reply", nonce, body), the parts joined by newlines.
 */
public final class LockerKey {
    /** No 0, 1, I, L or O, so that a key can be read aloud and typed. */
    private static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    public static final int LENGTH = 24;
    private static final SecureRandom RANDOM = new SecureRandom();

    private LockerKey() {
    }

    public static String generate() {
        var out = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) out.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return out.toString();
    }

    public static String proof(String key, String kind, String nonce, String body) {
        var signed = String.join("\n", "trunkline-locker-v1", kind, nonce, body);
        return Crypto.toHex(Crypto.hmacSha256(key.getBytes(StandardCharsets.UTF_8),
                signed.getBytes(StandardCharsets.UTF_8)));
    }

    public static boolean proves(String key, String kind, String nonce, String body, String proof) {
        return !key.isEmpty() && Crypto.equals(proof(key, kind, nonce, body).getBytes(StandardCharsets.UTF_8),
                proof.getBytes(StandardCharsets.UTF_8));
    }
}
