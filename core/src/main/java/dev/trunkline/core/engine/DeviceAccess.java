package dev.trunkline.core.engine;

import static dev.trunkline.core.engine.NetEngine.*;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.security.Crypto;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Device and home passwords, who has typed them, and what a server operator provisions. Engine lock held by each
 * call.
 */
final class DeviceAccess {
    private final NetEngine engine;

    DeviceAccess(NetEngine engine) {
        this.engine = engine;
    }

    /** Wrong passwords of computers for each device, within the last minute. */
    private static final int WRONG_PER_DEVICE = 30;

    private final Map<NodePos, ArrayDeque<Long>> wrongAt = new HashMap<>();

    /** Sets (or with null removes) the admin password of a device. Called by the owner's GUI. */
    public void setDevicePassword(NodePos pos, byte[] password) {
        engine.run(() -> {
            if (engine.graph.get(pos) == null) throw new NetException("not_found", "no device there");
            if (password == null) {
                engine.locks.remove(pos);
            } else {
                if (password.length < 1 || password.length > 128) throw new NetException("invalid", "password length");
                var salt = Crypto.randomBytes(16);
                engine.locks.put(pos, new Lock(salt, Crypto.passwordHash(password, salt, 10_000)));
            }
            engine.unlocked.values().forEach(list -> list.remove(pos));
        });
    }

    /**
     * Makes a password kept elsewhere, hashed the same way, the device's password; nothing changes if it is
     * that already.
     */
    public void adoptDevicePassword(NodePos pos, byte[] salt, byte[] hash) {
        engine.run(() -> {
            if (engine.graph.get(pos) == null) throw new NetException("not_found", "no device there");
            var old = engine.locks.get(pos);
            if (old != null && Crypto.equals(old.hash(), hash)) return;
            engine.locks.put(pos, new Lock(salt.clone(), hash.clone()));
            engine.unlocked.values().forEach(list -> list.remove(pos));
        });
    }

    /** The password of a managed router which gives its home side only; null removes it. */
    public void setHomePassword(NodePos pos, byte[] password) {
        engine.run(() -> {
            if (engine.graph.get(pos) == null) throw new NetException("not_found", "no device there");
            if (password == null) {
                engine.homeLocks.remove(pos);
            } else {
                engine.homeLocks.put(pos, lockFor(password));
            }
            engine.homeUnlocked.values().forEach(list -> list.remove(pos));
        });
    }

    private static Lock lockFor(byte[] password) {
        if (password.length < 1 || password.length > 128) throw new NetException("invalid", "password length");
        var salt = Crypto.randomBytes(16);
        return new Lock(salt, Crypto.passwordHash(password, salt, 10_000));
    }

    private static boolean opens(Lock lock, byte[] password) {
        return lock != null && password.length <= 128
                && Crypto.equals(lock.hash(), Crypto.passwordHash(password, lock.salt(), 10_000));
    }

    public Object homePasswordStamp(NodePos pos) {
        return engine.locked(() -> engine.homeLocks.get(pos));
    }

    public boolean checkHomePassword(NodePos pos, byte[] password) {
        return engine.locked(() -> opens(engine.homeLocks.get(pos), password));
    }

    /** Whether this computer typed the home password of the router, which is still a managed one. */
    public boolean isHomeUnlocked(int hostId, NodePos pos) {
        return engine.locked(() -> managed(pos) && engine.homeUnlocked.getOrDefault(hostId, List.of()).contains(pos));
    }

    /** A home router whose owner has switched "Managed by provider" on. */
    public boolean managed(NodePos pos) {
        return engine.locked(() -> {
            var spec = engine.graph.get(pos);
            return spec != null && spec.kind() == NodeKind.ROUTER && spec.attribute("managed").equals("true")
                    && engine.role(pos) == RouterRole.HOME;
        });
    }

    /** Whether only the owner, operators and creative mode may remove the block. */
    public boolean removalProtected(NodePos pos) {
        return engine.locked(() -> {
            var spec = engine.graph.get(pos);
            return spec != null && (spec.attribute("keep").equals("true") || spec.attribute("managed").equals("true"));
        });
    }

    /** Stands for the password the device has now, or null: another one, or none, gives another answer. */
    public Object devicePasswordStamp(NodePos pos) {
        return engine.locked(() -> engine.locks.get(pos));
    }

    /**
     * Whether this is the device's password, for a player at it. No computer's attempts are spent; the caller
     * limits how often a player may ask.
     */
    public boolean checkDevicePassword(NodePos pos, byte[] password) {
        return engine.locked(() -> {
            var lock = engine.locks.get(pos);
            return lock != null && password.length <= 128
                    && Crypto.equals(lock.hash(), Crypto.passwordHash(password, lock.salt(), 10_000));
        });
    }

    /** Unlocks a device for one computer until it stops. A device without a password cannot be unlocked. */
    public boolean unlockDevice(int hostId, NodePos pos, byte[] password) {
        return engine.locked(() -> {
            engine.sweep(engine.passwordAttempts);
            var attempts = engine.passwordAttempts.computeIfAbsent(hostId, k -> new ArrayDeque<>());
            while (!attempts.isEmpty() && engine.now - attempts.peek() >= 1200) attempts.poll();
            if (attempts.size() >= engine.limits.maxPasswordAttemptsPerMinute) {
                throw new NetException("rate_limited", "too many password attempts");
            }
            // And for each device, so that a row of computers guesses no faster than a few.
            wrongAt.values().removeIf(times -> times.isEmpty() || engine.now - times.peekLast() >= 1200);
            var wrong = wrongAt.computeIfAbsent(pos, k -> new ArrayDeque<>());
            while (!wrong.isEmpty() && engine.now - wrong.peek() >= 1200) wrong.poll();
            if (wrong.size() >= WRONG_PER_DEVICE) {
                throw new NetException("rate_limited", "too many password attempts on this device");
            }
            attempts.add(engine.now);
            if (opens(engine.locks.get(pos), password)) {
                remember(engine.unlocked, hostId, pos);
            } else if (managed(pos) && opens(engine.homeLocks.get(pos), password)) {
                remember(engine.homeUnlocked, hostId, pos);
            } else {
                wrong.add(engine.now);
                return false;
            }
            return true;
        });
    }

    private static void remember(Map<Integer, List<NodePos>> unlocks, int hostId, NodePos pos) {
        var list = unlocks.computeIfAbsent(hostId, k -> new ArrayList<>());
        if (!list.contains(pos)) list.add(pos);
    }

    /** Password hashing is rate limited per computer: 200,000 iterations in a burst, 20,000 a second after. */
    public boolean consumeHashBudget(int hostId, int iterations) {
        return engine.locked(() -> {
            if (engine.hashBudgets.size() > LIMITER_ENTRIES) {
                engine.hashBudgets.values().removeIf(b -> b[0] + (engine.now - b[1]) * 1000 >= HASH_BURST); // full again
            }
            var budget = engine.hashBudgets.computeIfAbsent(hostId, k -> new long[] { HASH_BURST, engine.now });
            budget[0] = Math.min(HASH_BURST, budget[0] + (engine.now - budget[1]) * 1000);
            budget[1] = engine.now;
            if (iterations > budget[0]) return false;
            budget[0] -= iterations;
            return true;
        });
    }

    /** Keeps a computer unlocked which has just set the device's password, as a player stays who did so. */
    public void keepUnlocked(int hostId, NodePos pos) {
        engine.run(() -> remember(engine.unlocked, hostId, pos));
    }

    /** Whether an interface of this device has its address set by hand. */
    public boolean staticInterface(DeviceId device) {
        return engine.locked(() -> {
            engine.derived.refresh();
            return engine.byDevice.getOrDefault(device, List.of()).stream().anyMatch(m -> m.iface().staticMode);
        });
    }

    public boolean isUnlocked(int hostId, NodePos pos) {
        return engine.locked(() -> engine.unlocked.getOrDefault(hostId, List.of()).contains(pos));
    }

    /** Server operator only: what {@code trunkline.provision()} returns to this computer. */
    public void setProvision(int hostId, String role, Map<String, Object> config) {
        engine.run(() -> {
            if (role == null) {
                engine.provisions.remove(hostId);
                return;
            }
            checkProvisionRoom(engine.provisions, hostId);
            engine.provisions.put(hostId, provisionOf(role, config));
        });
    }

    /**
     * The same, attached to a network interface (a NIC block's or wireless upgrade's device id): whichever
     * computer uses it gets the data, unless the computer has its own.
     */
    public void setProvision(DeviceId device, String role, Map<String, Object> config) {
        engine.run(() -> {
            if (role == null) {
                engine.deviceProvisions.remove(device);
                return;
            }
            checkProvisionRoom(engine.deviceProvisions, device);
            engine.deviceProvisions.put(device, provisionOf(role, config));
        });
    }

    /** Provisions are an operator's data: at the limit a new one is refused, none is thrown away. */
    <K> void checkProvisionRoom(Map<K, Provision> into, K key) {
        if (!into.containsKey(key) && into.size() >= engine.limits.maxSavedInterfaces) {
            throw new NetException("limit", "too many provisioned computers");
        }
    }

    static Provision provisionOf(String role, Map<String, Object> config) {
        var json = Json.write(config);
        if (json.length() > 32_768) throw new NetException("too_large", "provision config too large");
        return new Provision(role, json);
    }
}
