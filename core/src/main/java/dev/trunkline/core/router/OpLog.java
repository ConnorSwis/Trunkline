package dev.trunkline.core.router;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.persist.Tree;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The operation ids already applied, so that a retried grant adds nothing twice. At most {@link #PER_SCOPE} for
 * each scope (a router's device id, or a base's position); none younger than {@link #KEEP_MILLIS} is dropped, so a
 * full log of young ids refuses with {@code limit}. Called under the engine lock.
 *
 * <p>Owner: carrier (internet contract section 4).
 */
public final class OpLog {
    public static final int PER_SCOPE = 256;
    public static final long KEEP_MILLIS = 24L * 3600 * 1000;
    public static final int MAX_OP = 64;

    public record Done(String op, String subject, long at) {
    }

    /** Scope to op to record, oldest record first. */
    private final Map<String, LinkedHashMap<String, Done>> scopes = new TreeMap<>();

    /** Throws {@code invalid} unless {@code op} is 1 to 64 printable characters. */
    public static String check(String op) {
        if (op == null || op.isEmpty() || op.length() > MAX_OP || !op.chars().allMatch(c -> c > 32 && c < 127)) {
            throw new NetException("invalid", "an operation id is 1 to " + MAX_OP + " printable characters");
        }
        return op;
    }

    /** The record of an op, or null. */
    public Done find(String scope, String op) {
        var log = scopes.get(scope);
        return log == null ? null : log.get(op);
    }

    /**
     * Whether an op was applied before. The same id used for something else is a {@code conflict}, so that a
     * mixed-up retry cannot pass for a finished one.
     */
    boolean done(String scope, String op, String subject) {
        var old = find(scope, check(op));
        if (old == null) return false;
        if (!old.subject().equals(subject)) throw new NetException("conflict", "that operation id was used for " + old.subject());
        return true;
    }

    /** Throws {@code limit} when another op could not be recorded now. */
    public void room(String scope, long now) {
        var log = scopes.get(scope);
        if (log == null || log.size() < PER_SCOPE) return;
        if (now - log.values().iterator().next().at() < KEEP_MILLIS) {
            throw new NetException("limit", "too many grants in a day; try again later");
        }
    }

    /** Records an op before its effect is saved; throws {@code limit} when it cannot be kept. */
    public void record(String scope, String op, String subject, long now) {
        check(op);
        room(scope, now);
        var log = scopes.computeIfAbsent(scope, key -> new LinkedHashMap<>());
        if (log.size() >= PER_SCOPE && !log.containsKey(op)) {
            var oldest = log.values().iterator();
            oldest.next();
            oldest.remove();
        }
        log.put(op, new Done(op, subject, now));
    }

    public void forget(String scope) {
        scopes.remove(scope);
    }

    /** The records of one scope, oldest first, for a device which is taken along. */
    public List<Tree> save(String scope) {
        var out = new ArrayList<Tree>();
        for (var done : scopes.getOrDefault(scope, new LinkedHashMap<>()).values()) {
            out.add(new Tree().put("op", done.op()).put("subject", done.subject()).put("at", done.at()));
        }
        return out;
    }

    /** Puts back what {@link #save(String)} gave, so that a retried grant still adds nothing. */
    public void load(String scope, List<Tree> ops) {
        if (ops.isEmpty()) return;
        var log = scopes.computeIfAbsent(scope, key -> new LinkedHashMap<>());
        for (var op : ops) {
            if (log.size() >= PER_SCOPE) break;
            log.put(op.getString("op"), new Done(op.getString("op"), op.getString("subject"), op.getLong("at")));
        }
    }

    public Tree save() {
        var list = new ArrayList<Tree>();
        scopes.forEach((scope, log) -> {
            var ops = new ArrayList<Tree>();
            for (var done : log.values()) {
                ops.add(new Tree().put("op", done.op()).put("subject", done.subject()).put("at", done.at()));
            }
            list.add(new Tree().put("scope", scope).put("ops", ops));
        });
        return new Tree().put("scopes", list);
    }

    public void load(Tree tree) {
        scopes.clear();
        if (!tree.has("scopes")) return;
        for (var scope : tree.getTrees("scopes")) {
            var log = new LinkedHashMap<String, Done>();
            for (var op : scope.getTrees("ops")) {
                log.put(op.getString("op"), new Done(op.getString("op"), op.getString("subject"), op.getLong("at")));
            }
            scopes.put(scope.getString("scope"), log);
        }
    }
}
