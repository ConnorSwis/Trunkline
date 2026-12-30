package dev.trunkline.mod.identity;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.secure.Signed;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.mod.net.NetworkService;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;

/**
 * Checks signed statements (SIM passes) against the registered key of the issuing domain, off
 * the server thread: the owner key is looked up on the server thread, {@code Signed.verify} runs on one worker,
 * and the answer comes back on the server thread. A good answer is cached until the statement expires. At most
 * {@link #QUEUE} checks wait.
 *
 * <p>Owner: carrier (internet contract section 5).
 */
public final class SignedCheck {
    public static final int QUEUE = 16;
    private static final int CACHE = 256;

    /** {@code code} is "" when good, else {@code invalid}, {@code untrusted}, {@code expired} or {@code not_found}. */
    public record Result(Signed.Verified verified, String code) {
        public boolean ok() {
            return verified != null;
        }
    }

    private record Key(String token, String purpose, String owner) {
    }

    private static SignedCheck current;

    private final MinecraftServer server;
    private final Map<Key, Result> cache = new LinkedHashMap<>(16, 0.75f, true);
    private ExecutorService worker;
    private int waiting;
    private volatile boolean stopped;

    private SignedCheck(MinecraftServer server) {
        this.server = server;
    }

    public static SignedCheck get(MinecraftServer server) {
        if (current == null || current.server != server) current = new SignedCheck(server);
        return current;
    }

    public static void stop(MinecraftServer server) {
        if (current != null && current.server == server) {
            current.stopped = true;
            if (current.worker != null) current.worker.shutdownNow();
            current = null;
        }
    }

    /**
     * Checks {@code token} for {@code purpose}. {@code done} runs on the server thread, at once when the answer is
     * cached. False, without calling {@code done}, when the queue is full. Server thread only.
     */
    public boolean check(String token, String purpose, Consumer<Result> done) {
        String owner;
        try {
            owner = owner(Signed.issuer(token));
        } catch (NetException e) {
            done.accept(new Result(null, e.code));
            return true;
        }
        if (owner == null) {
            done.accept(new Result(null, "not_found"));
            return true;
        }
        var key = new Key(token, purpose, owner);
        var cached = cache.get(key);
        if (cached != null) {
            if (expires(cached) > System.currentTimeMillis()) {
                done.accept(cached);
                return true;
            }
            cache.remove(key);
        }
        if (waiting >= QUEUE) return false;
        if (worker == null) {
            worker = Executors.newSingleThreadExecutor(task -> {
                var thread = new Thread(task, "trunkline-verify");
                thread.setDaemon(true);
                return thread;
            });
        }
        waiting++;
        try {
            worker.execute(() -> {
                var result = verify(token, purpose, owner);
                if (!stopped) server.execute(() -> finish(key, result, done));
            });
        } catch (RejectedExecutionException e) {
            waiting--;
            return false;
        }
        return true;
    }

    /** The owner key of the domain the issuer belongs to, or null. */
    private String owner(String issuer) {
        var service = NetworkService.current();
        if (service == null || service.engine() == null) return null;
        var engine = service.engine();
        return engine.locked(() -> {
            for (var name = issuer; ; name = name.substring(name.indexOf('.') + 1)) {
                var owner = engine.registry().owner(name);
                if (owner != null || name.indexOf('.') < 0) return owner;
            }
        });
    }

    private static Result verify(String token, String purpose, String owner) {
        try {
            return new Result(Signed.verify(token, purpose, Crypto.fromHex(owner), System.currentTimeMillis()), "");
        } catch (NetException e) {
            return new Result(null, e.code);
        } catch (RuntimeException e) {
            return new Result(null, "invalid");
        }
    }

    private static long expires(Result result) {
        return result.verified().payload().get("exp") instanceof Long at ? at : 0;
    }

    private void finish(Key key, Result result, Consumer<Result> done) {
        waiting--;
        if (stopped) return;
        if (result.ok()) {
            cache.put(key, result);
            if (cache.size() > CACHE) {
                var oldest = cache.keySet().iterator();
                oldest.next();
                oldest.remove();
            }
        }
        done.accept(result);
    }
}
