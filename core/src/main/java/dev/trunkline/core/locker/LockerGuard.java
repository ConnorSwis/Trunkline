package dev.trunkline.core.locker;

import dev.trunkline.core.security.Crypto;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Stands between the network and one locker: hands out single-use nonces, checks proofs, answers a repeated call
 * with the reply it already gave instead of doing it again, and stops answering a source which asks too often or
 * proves wrongly. Everything it keeps is bounded. Times are in ticks.
 */
public final class LockerGuard {
    public static final int NONCE_TICKS = 200;
    public static final int REPLY_TICKS = 200;
    public static final int HELLOS = 30;
    public static final int HELLO_WINDOW = 200;
    public static final int BAD_PROOFS = 5;
    public static final int BAD_WINDOW = 1200;
    private static final int ENTRIES = 64;
    /** How many nonces one source may have waiting: its own oldest goes first, never another's to make room. */
    public static final int NONCES_A_SOURCE = 4;

    public enum Verdict {
        /** Do the call, then give the reply to {@link #answered}. */
        RUN,
        /** Done before: send {@link Result#reply} again. */
        AGAIN,
        /** Tell the source it was refused. */
        REFUSE,
        /** Say nothing. */
        SILENT
    }

    public record Result(Verdict verdict, String reply) {
    }

    private static final class Call {
        final String source;
        final long expires;
        boolean taken;
        String reply;

        Call(String source, long expires) {
            this.source = source;
            this.expires = expires;
        }
    }

    /** Whether {@code proof} shows that the caller has the key. */
    public interface Prover {
        boolean proves(String key, String kind, String nonce, String body, String proof);
    }

    private final Prover prover;

    public LockerGuard() {
        this(LockerKey::proves);
    }

    /** For other services which are guarded the same way but sign their own messages. */
    public LockerGuard(Prover prover) {
        this.prover = prover;
    }

    private final Map<String, Call> nonces = new LinkedHashMap<>();
    private final Map<String, ArrayDeque<Long>> hellos = new LinkedHashMap<>();
    private final Map<String, ArrayDeque<Long>> bad = new LinkedHashMap<>();

    private static <V> void bound(Map<String, V> map) {
        var it = map.keySet().iterator();
        while (map.size() > ENTRIES && it.hasNext()) {
            it.next();
            it.remove();
        }
    }

    private static boolean full(Map<String, ArrayDeque<Long>> map, String source, int limit, int window, long now) {
        var times = map.get(source);
        if (times == null) return false;
        while (!times.isEmpty() && now - times.getFirst() >= window) times.removeFirst();
        if (times.isEmpty()) map.remove(source);
        return times.size() >= limit;
    }

    private static void count(Map<String, ArrayDeque<Long>> map, String source, long now) {
        map.computeIfAbsent(source, k -> new ArrayDeque<>()).addLast(now);
        bound(map);
    }

    /** A new nonce for this source, or null if it is to get no answer. */
    public String hello(String source, long now) {
        if (full(bad, source, BAD_PROOFS, BAD_WINDOW, now) || full(hellos, source, HELLOS, HELLO_WINDOW, now)) {
            return null;
        }
        count(hellos, source, now);
        nonces.values().removeIf(call -> call.expires <= now);
        long own = nonces.values().stream().filter(call -> call.source.equals(source)).count();
        for (var it = nonces.values().iterator(); own >= NONCES_A_SOURCE && it.hasNext();) {
            if (it.next().source.equals(source)) {
                it.remove();
                own--;
            }
        }
        var nonce = Crypto.toHex(Crypto.randomBytes(16));
        nonces.put(nonce, new Call(source, now + NONCE_TICKS));
        bound(nonces);
        return nonce;
    }

    public Result call(String source, String key, String nonce, String body, String proof, long now) {
        if (full(bad, source, BAD_PROOFS, BAD_WINDOW, now)) return new Result(Verdict.SILENT, null);
        var call = nonces.get(nonce);
        if (call == null || call.expires <= now || !call.source.equals(source)) {
            return new Result(Verdict.REFUSE, null);
        }
        if (!prover.proves(key, "call", nonce, body, proof)) {
            nonces.remove(nonce);
            count(bad, source, now);
            return new Result(Verdict.REFUSE, null);
        }
        if (call.taken) {
            return call.reply == null ? new Result(Verdict.SILENT, null) : new Result(Verdict.AGAIN, call.reply);
        }
        call.taken = true;
        return new Result(Verdict.RUN, null);
    }

    public void answered(String nonce, String reply) {
        var call = nonces.get(nonce);
        if (call != null) call.reply = reply;
    }
}
