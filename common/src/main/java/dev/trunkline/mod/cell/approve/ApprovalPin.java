package dev.trunkline.mod.cell.approve;

import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The approval PIN (docs/protocols/phone.md): 4 to 8 digits, kept as a PBKDF2 hash with a random salt.
 * It stops another player who picks up the phone, not a server operator. The PIN itself is never stored, shown or
 * logged. Hashing is slow on purpose, so it runs on {@link #HASHING}, never on the server thread.
 */
public final class ApprovalPin {
    public static final int MIN_DIGITS = 4;
    public static final int MAX_DIGITS = 8;
    private static final int ITERATIONS = 100_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    public static final Executor HASHING = hashing();

    private ApprovalPin() {
    }

    private static Executor hashing() {
        var pool = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32), task -> {
            var thread = new Thread(task, "trunkline-pin");
            thread.setDaemon(true);
            return thread;
        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    public static boolean wellFormed(String pin) {
        return pin != null && pin.length() >= MIN_DIGITS && pin.length() <= MAX_DIGITS
                && pin.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    public static byte[] salt() {
        var out = new byte[16];
        RANDOM.nextBytes(out);
        return out;
    }

    public static byte[] hash(String pin, byte[] salt) {
        return Crypto.passwordHash(pin.getBytes(StandardCharsets.UTF_8), salt, ITERATIONS);
    }

    public static boolean matches(String pin, byte[] salt, byte[] hash) {
        return wellFormed(pin) && Crypto.equals(hash(pin, salt), hash);
    }
}
