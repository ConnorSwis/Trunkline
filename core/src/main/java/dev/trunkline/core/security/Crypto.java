package dev.trunkline.core.security;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Facade over the JDK primitives. Everything works on bytes. */
public final class Crypto {
    public static final int MAX_RANDOM_BYTES = 4096;
    public static final int MAX_ITERATIONS = 200_000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] PKCS8_PREFIX = HexFormat.of().parseHex("302e020100300506032b657004220420");
    private static final byte[] X509_PREFIX = HexFormat.of().parseHex("302a300506032b6570032100");

    /** An Ed25519 key pair as the raw 32-byte private seed and 32-byte public key. */
    public record KeyPair(byte[] privateSeed, byte[] publicKey) {
    }

    private Crypto() {
    }

    public static byte[] randomBytes(int count) {
        if (count < 0 || count > MAX_RANDOM_BYTES) throw new IllegalArgumentException("invalid length");
        var out = new byte[count];
        RANDOM.nextBytes(out);
        return out;
    }

    public static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Mac mac(byte[] key) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            // HMAC zero-pads short keys, so a single zero byte is the empty key (which SecretKeySpec refuses).
            mac.init(new SecretKeySpec(key.length == 0 ? new byte[1] : key, "HmacSHA256"));
            return mac;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] hmacSha256(byte[] key, byte[] data) {
        return mac(key).doFinal(data);
    }

    /** Constant-time comparison (for equal lengths). */
    public static boolean equals(byte[] a, byte[] b) {
        return MessageDigest.isEqual(a, b);
    }

    /** PBKDF2-HMAC-SHA256, 32 bytes. Byte-exact for binary passwords, unlike the JDK's char[] factory. */
    public static byte[] passwordHash(byte[] password, byte[] salt, int iterations) {
        if (iterations < 1 || iterations > MAX_ITERATIONS) throw new IllegalArgumentException("invalid iteration count");
        var mac = mac(password);
        mac.update(salt);
        mac.update(new byte[] { 0, 0, 0, 1 });
        var u = mac.doFinal();
        var out = u.clone();
        for (int i = 1; i < iterations; i++) {
            u = mac.doFinal(u);
            for (int j = 0; j < out.length; j++) out[j] ^= u[j];
        }
        return out;
    }

    public static String toHex(byte[] data) {
        return HexFormat.of().formatHex(data);
    }

    public static byte[] fromHex(String hex) {
        return HexFormat.of().parseHex(hex);
    }

    public static KeyPair ed25519KeyPair() {
        try {
            var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            var priv = pair.getPrivate().getEncoded();
            var pub = pair.getPublic().getEncoded();
            return new KeyPair(Arrays.copyOfRange(priv, priv.length - 32, priv.length),
                    Arrays.copyOfRange(pub, pub.length - 32, pub.length));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] ed25519Sign(byte[] seed, byte[] message) {
        if (seed.length != 32) throw new IllegalArgumentException("private key must be 32 bytes");
        try {
            var key = KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(concat(PKCS8_PREFIX, seed)));
            var signature = Signature.getInstance("Ed25519");
            signature.initSign(key);
            signature.update(message);
            return signature.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("invalid private key");
        }
    }

    /** False for any malformed key or signature. */
    public static boolean ed25519Verify(byte[] publicKey, byte[] message, byte[] signature) {
        if (publicKey.length != 32 || signature.length != 64) return false;
        try {
            var key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(concat(X509_PREFIX, publicKey)));
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(message);
            return verifier.verify(signature);
        } catch (GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        var out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
