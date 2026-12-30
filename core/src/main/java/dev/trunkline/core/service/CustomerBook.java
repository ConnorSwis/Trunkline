package dev.trunkline.core.service;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;

/**
 * The one record a router keeps for a device id, with the use it counted and the receipts of the requests it applied.
 * Whatever forwards, measures, explains or shows service asks this class. Limits:
 * {@code down} and {@code up} are bytes a second (0 none), {@code bytes} what is left (-1 none), {@code ends} a wall
 * clock time in milliseconds (0 never). Called under the engine lock; {@link #admit} and {@link #charge} do not
 * allocate once a device is known.
 */
public final class CustomerBook {
    public static final long MIN_RATE = 1_000;
    public static final long MAX_RATE = 1_000_000_000L;
    public static final long MAX_BYTES = 1_000_000_000_000_000L;
    public static final long MAX_ENDS = 1_000_000_000_000_000L;

    public static final int MAX_RECORDS = 1024;
    public static final int MAX_USAGE = 1024;
    /** Every record may be named and every record may be blocked. */
    public static final int MAX_NAMES = MAX_RECORDS;
    public static final int MAX_RESERVATIONS = 256;
    public static final int MAX_BLOCKED = MAX_RECORDS;
    public static final int MAX_RECEIPTS = 4096;
    public static final long KEEP_MILLIS = 24L * 3600 * 1000;
    public static final int MAX_REQUEST_ID = 64;

    /** Answers of {@link #admit} which are not a delay. */
    public static final long RESTRICTED = -1;
    public static final long RATE_LIMITED = -2;

    /** A rate holds back at most this long; more is dropped. */
    private static final long MAX_DELAY_US = 2_000_000;
    private static final long MIN_BURST = 65_536;
    private static final int ALL = 7;

    /** What service is for. */
    public enum Kind {
        DATA, VOICE, TEXT;

        public String word() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** The same word in programs, events and screens; the first that holds. */
    public enum State {
        BLOCKED, WAITING, ENDED, USED_UP, ACTIVE, OPEN, CLOSED;

        public String word() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** A record as it is now. Without {@code service} the limits are all none and {@code allow} is empty. */
    public record Record(DeviceId device, String name, Ip4 address, boolean blocked, boolean service, long down,
            long up, long bytes, long ends, Set<Kind> allow, long revision, long usedDown, long usedUp,
            long lastSeen) {
        /** Whether anybody set anything: a row which only counted use is not a record a player made. */
        public boolean set() {
            return service || blocked || address != null || !name.isEmpty();
        }
    }

    /** Only what was named changes. */
    public static final class Change {
        public String name;
        public Ip4 address;
        public boolean setAddress;
        public Boolean blocked;
        public Boolean approved;
        public Long down;
        public Long up;
        public Long bytes;
        public Long ends;
        public Set<Kind> allow;
        public boolean noService;
        public long addBytes;
        public long addSeconds;

        public Change name(String value) {
            name = value;
            return this;
        }

        /** Null takes the reservation away. */
        public Change address(Ip4 value) {
            address = value;
            setAddress = true;
            return this;
        }

        public Change blocked(boolean value) {
            blocked = value;
            return this;
        }

        public Change approved(boolean value) {
            approved = value;
            return this;
        }

        public Change down(long value) {
            down = value;
            return this;
        }

        public Change up(long value) {
            up = value;
            return this;
        }

        public Change bytes(long value) {
            bytes = value;
            return this;
        }

        public Change ends(long value) {
            ends = value;
            return this;
        }

        public Change allow(Set<Kind> value) {
            allow = value;
            return this;
        }

        public Change noService() {
            noService = true;
            return this;
        }

        public Change addBytes(long value) {
            addBytes = value;
            return this;
        }

        public Change addSeconds(long value) {
            addSeconds = value;
            return this;
        }

        /** Whether any field of the service is named. */
        public boolean service() {
            return down != null || up != null || bytes != null || ends != null || allow != null || addBytes != 0
                    || addSeconds != 0;
        }

        private String text() {
            return Parts.of(name, setAddress, address, blocked, approved, down, up, bytes, ends,
                    allow == null ? null : mask(allow), noService, addBytes, addSeconds);
        }
    }

    /** {@code requestId} null for none; {@code revision} -1 is not checked, 0 expects no record. */
    public record Options(String requestId, long revision) {
        public static final Options NONE = new Options(null, -1);
    }

    /** The record as the change left it; {@code repeated} when the request had been applied before. */
    public record Result(Record record, String requestId, boolean repeated) {
    }

    /** What a request did; {@code subject} is what it was done to. */
    public record Receipt(String requestId, String subject, String hash, long at, Tree result) {
    }

    /** A service whose time ran out. */
    public record Ended(DeviceId router, DeviceId device) {
    }

    private static final class Parts {
        static String of(Object... parts) {
            var text = new StringBuilder();
            for (var part : parts) {
                var s = String.valueOf(part);
                text.append(part == null ? -1 : s.length()).append(':').append(s);
            }
            return text.toString();
        }
    }

    /** The row of one device, for {@link #find}: the router's own to change. */
    public static final class Entry {
        private Entry() {
        }

        /** Whether service was set. */
        public boolean service() {
            return service;
        }

        String name = "";
        Ip4 address;
        boolean blocked;
        /** Of a blocked customer's home router, whose it is: the block follows that player to other routers. */
        String owner = "";
        boolean service;
        long down;
        long up;
        long bytes = -1;
        long ends;
        int allow;
        long revision;
        long usedDown;
        long usedUp;
        long seen;
        /** Token buckets, up then down; a rate of 0 is not filled yet. Not saved. */
        final double[] tokens = new double[2];
        final long[] rate = new long[2];
        final long[] tick = new long[2];

        boolean set() {
            return service || blocked || address != null || !name.isEmpty();
        }
    }

    private static final class Ledger {
        long revision;
        /** Least recently busy first, so that the first row without anything set is the one to forget. */
        final LinkedHashMap<DeviceId, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
        final LinkedHashMap<String, Receipt> receipts = new LinkedHashMap<>();
        /*
         * Counts and indexes of the rows with anything set, kept as rows change so that no change and no packet
         * walks the table: {@link #untrack} before a row is altered or removed, {@link #track} after.
         */
        int set;
        int names;
        final TreeMap<DeviceId, Ip4> addresses = new TreeMap<>();
        final Map<Ip4, DeviceId> reserved = new HashMap<>();
        /** Blocked device to the player its block follows, or "". */
        final TreeMap<DeviceId, String> blocked = new TreeMap<>();

        void track(DeviceId device, Entry e) {
            if (e.set()) set++;
            if (!e.name.isEmpty()) names++;
            if (e.address != null) {
                addresses.put(device, e.address);
                reserved.put(e.address, device);
            }
            if (e.blocked) blocked.put(device, e.owner);
        }

        void untrack(DeviceId device, Entry e) {
            if (e.set()) set--;
            if (!e.name.isEmpty()) names--;
            if (e.address != null) {
                addresses.remove(device);
                reserved.remove(e.address, device);
            }
            if (e.blocked) blocked.remove(device);
        }
    }

    private record Deadline(long at, DeviceId router, DeviceId device) {
    }

    private final Map<DeviceId, Ledger> routers = new HashMap<>();
    private final PriorityQueue<Deadline> deadlines = new PriorityQueue<>((a, b) -> Long.compare(a.at, b.at));
    private int deadlineLimit = MAX_RECORDS;

    public static String checkRequestId(String id) {
        if (id == null || id.isEmpty() || id.length() > MAX_REQUEST_ID || !id.chars().allMatch(c -> c > 32 && c < 127)) {
            throw new NetException("invalid", "a requestId is 1 to " + MAX_REQUEST_ID + " printable characters");
        }
        return id;
    }

    /** The limits of a speed, an amount of data and an end, as records and sales have them. */
    public static void checkLimits(long rate, long bytes, long ends) {
        if (rate != 0 && (rate < MIN_RATE || rate > MAX_RATE)) {
            throw new NetException("invalid", "a speed is at least " + MIN_RATE + " bytes a second, or false for none");
        }
        if (bytes < -1 || bytes > MAX_BYTES) throw new NetException("invalid", "invalid amount of data");
        if (ends < 0 || ends > MAX_ENDS) throw new NetException("invalid", "invalid end time");
    }

    /** What is left after adding: from nothing when no amount was set. */
    public static long addBytes(long left, long more) {
        if (more < 0) throw new NetException("invalid", "nothing can be taken away by adding");
        long base = Math.max(0, left);
        if (more > MAX_BYTES - base) throw new NetException("invalid", "too much");
        return base + more;
    }

    /** The end after adding: counted from the later of now and the end there was. */
    public static long addSeconds(long ends, long seconds, long now) {
        if (seconds < 0) throw new NetException("invalid", "nothing can be taken away by adding");
        long base = Math.max(now, ends);
        if (seconds > (MAX_ENDS - base) / 1000) throw new NetException("invalid", "too long");
        return base + seconds * 1000;
    }

    // ---- reading ----

    /** The row of a device, or null: what the hot path looks up once and hands to {@link #admit} and {@link #charge}. */
    public Entry find(DeviceId router, DeviceId device) {
        if (device == null) return null;
        var ledger = routers.get(router);
        return ledger == null ? null : ledger.entries.get(device);
    }

    private static Record view(DeviceId device, Entry e) {
        return new Record(device, e.name, e.address, e.blocked, e.service, e.down, e.up, e.bytes, e.ends, kinds(e.allow),
                e.revision, e.usedDown, e.usedUp, e.seen);
    }

    /** The record of a device, also one which only counted its use; or null. */
    public Record record(DeviceId router, DeviceId device) {
        var entry = find(router, device);
        return entry == null ? null : view(device, entry);
    }

    /** The records somebody set something in, by device id. */
    public List<Record> records(DeviceId router) {
        var ledger = routers.get(router);
        if (ledger == null) return List.of();
        var out = new TreeMap<DeviceId, Record>();
        ledger.entries.entrySet().forEach(e -> {
            if (e.getValue().set()) out.put(e.getKey(), view(e.getKey(), e.getValue()));
        });
        return List.copyOf(out.values());
    }

    public int size(DeviceId router) {
        var ledger = routers.get(router);
        return ledger == null ? 0 : ledger.set;
    }

    /** The reserved addresses, as they are now. */
    public Map<DeviceId, Ip4> addresses(DeviceId router) {
        var ledger = routers.get(router);
        return ledger == null ? Map.of() : Collections.unmodifiableMap(ledger.addresses);
    }

    /** Who the address is reserved for, or null. */
    public DeviceId reservedFor(DeviceId router, Ip4 address) {
        var ledger = routers.get(router);
        return ledger == null ? null : ledger.reserved.get(address);
    }

    public String name(DeviceId router, DeviceId device) {
        var entry = find(router, device);
        return entry == null ? "" : entry.name;
    }

    /** Whether service was set: it holds from then on, running or ended, until it is taken away. */
    public boolean hasService(DeviceId router, DeviceId device) {
        var entry = find(router, device);
        return entry != null && entry.service;
    }

    /** Whether there is service with time and data left, for this use. */
    public boolean serves(DeviceId router, DeviceId device, Kind kind, long wall) {
        var entry = find(router, device);
        return entry != null && serves(entry, kind, wall);
    }

    private static boolean serves(Entry e, Kind kind, long wall) {
        return e.service && (e.ends == 0 || wall < e.ends) && e.bytes != 0 && (e.allow & 1 << kind.ordinal()) != 0;
    }

    public State status(DeviceId router, DeviceId device, boolean barred, boolean waiting, boolean open, long wall) {
        var entry = find(router, device);
        if (barred || entry != null && entry.blocked) return State.BLOCKED;
        if (waiting) return State.WAITING;
        if (entry == null || !entry.service) return open ? State.OPEN : State.CLOSED;
        if (entry.ends != 0 && wall >= entry.ends) return State.ENDED;
        return entry.bytes == 0 ? State.USED_UP : State.ACTIVE;
    }

    // ---- the hot path ----

    /**
     * Whether a packet from ({@code down} false) or to a device may pass: the microseconds its speed holds it back,
     * {@link #RESTRICTED} or {@link #RATE_LIMITED}. {@code free} traffic always may; {@code open} is the router's rule
     * for devices without service. Takes nothing: {@link #charge} does, once the packet is carried. Blocks are the
     * caller's to apply first.
     */
    public long admit(DeviceId router, DeviceId device, boolean down, Kind kind, boolean free, boolean open, int size,
            long wall, long tick) {
        return free ? 0 : admit(find(router, device), down, kind, false, open, size, wall, tick);
    }

    /** As {@link #admit(DeviceId, DeviceId, boolean, Kind, boolean, boolean, int, long, long)}, on a row found. */
    public long admit(Entry e, boolean down, Kind kind, boolean free, boolean open, int size, long wall, long tick) {
        if (free) return 0;
        if (e == null || !e.service) return open ? 0 : RESTRICTED;
        if (!serves(e, kind, wall)) return RESTRICTED;
        long rate = down ? e.down : e.up;
        if (rate == 0) return 0;
        long burst = Math.max(MIN_BURST, rate * 2);
        int way = down ? 1 : 0;
        if (e.rate[way] != rate) {
            e.rate[way] = rate;
            e.tokens[way] = burst;
            e.tick[way] = tick;
        }
        e.tokens[way] = Math.min(burst, e.tokens[way] + Math.max(0, tick - e.tick[way]) * rate / 20.0);
        e.tick[way] = tick;
        if (e.tokens[way] >= size) return 0;
        long delay = (long) ((size - e.tokens[way]) * 1_000_000 / rate);
        return delay > MAX_DELAY_US ? RATE_LIMITED : delay;
    }

    /**
     * Counts a packet which was carried; what is not free also uses up the service. Returns whether the data ran out
     * with this packet.
     */
    public boolean charge(DeviceId router, DeviceId device, boolean down, Kind kind, boolean free, int size,
            long wall) {
        return charge(router, device, find(router, device), down, kind, free, size, wall);
    }

    /** As {@link #charge(DeviceId, DeviceId, boolean, Kind, boolean, int, long)}; {@code e} is what {@link #find} gave. */
    public boolean charge(DeviceId router, DeviceId device, Entry e, boolean down, Kind kind, boolean free, int size,
            long wall) {
        if (device == null || size <= 0) return false;
        if (e != null) return count(e, down, free, size, wall);
        var ledger = routers.get(router);
        if (ledger == null) {
            ledger = new Ledger();
            routers.put(router, ledger);
        }
        // Both ends of a packet may be the same new device.
        var made = ledger.entries.get(device);
        if (made == null) {
            if (ledger.entries.size() - ledger.set >= MAX_USAGE) forgetIdle(ledger);
            made = new Entry();
            ledger.entries.put(device, made);
        }
        return count(made, down, free, size, wall);
    }

    private static boolean count(Entry e, boolean down, boolean free, int size, long wall) {
        if (down) e.usedDown += size;
        else e.usedUp += size;
        e.seen = wall;
        if (free || !e.service) return false;
        e.tokens[down ? 1 : 0] -= size;
        if (e.bytes <= 0) return false;
        e.bytes = Math.max(0, e.bytes - size);
        return e.bytes == 0;
    }

    private static void forgetIdle(Ledger ledger) {
        for (var each = ledger.entries.values().iterator(); each.hasNext();) {
            if (!each.next().set()) {
                each.remove();
                return;
            }
        }
    }

    // ---- changing ----

    private static String hash(String subject, String text) {
        return Crypto.toHex(Crypto.sha256((subject.length() + ":" + subject + text).getBytes(StandardCharsets.UTF_8)));
    }

    /** The first answer of a request which was applied, or null. Throws {@code conflict} for another use of its id. */
    public Result repeated(DeviceId router, DeviceId device, Change change, Options options) {
        if (options.requestId() == null) return null;
        var receipt = repeated(router, checkRequestId(options.requestId()), "device:" + device, change.text());
        return receipt == null ? null : new Result(decode(receipt.result()), receipt.requestId(), true);
    }

    /** As {@link #repeated(DeviceId, DeviceId, Change, Options)}, for anything a request can be applied to. */
    public Receipt repeated(DeviceId router, String requestId, String subject, String text) {
        var receipt = receipt(router, checkRequestId(requestId));
        if (receipt == null) return null;
        if (!receipt.hash().equals(hash(subject, text))) {
            throw new NetException("conflict", "that requestId was used for something else");
        }
        return receipt;
    }

    /** Throws {@code limit} when another receipt could not be kept now. A young one is never dropped. */
    public void room(DeviceId router, long now) {
        var ledger = routers.get(router);
        if (ledger == null || ledger.receipts.size() < MAX_RECEIPTS) return;
        if (now - ledger.receipts.values().iterator().next().at() < KEEP_MILLIS) {
            throw new NetException("limit", "too many requests in a day; try again later");
        }
    }

    /** Keeps what a request did; {@link #room} is asked before the change is made. */
    public void keep(DeviceId router, String requestId, String subject, String text, Tree result, long now) {
        var ledger = routers.computeIfAbsent(router, key -> new Ledger());
        while (ledger.receipts.size() >= MAX_RECEIPTS) {
            ledger.receipts.remove(ledger.receipts.keySet().iterator().next());
        }
        ledger.receipts.put(requestId, new Receipt(requestId, subject, hash(subject, text), now, result));
    }

    public Receipt receipt(DeviceId router, String requestId) {
        var ledger = routers.get(router);
        return ledger == null ? null : ledger.receipts.get(requestId);
    }

    /** The record a receipt of a device's change holds. */
    public static Record record(Receipt receipt) {
        return decode(receipt.result());
    }

    /**
     * Changes a record: all of it, or nothing. {@code approved} is not the book's to keep and is left to the caller.
     * What cannot be checked here, such as whether an address is on a network of the router, the caller checks first.
     */
    public Result apply(DeviceId router, DeviceId device, Change change, Options options, long now) {
        var again = repeated(router, device, change, options);
        if (again != null) return again;
        if (options.requestId() == null && (change.addBytes != 0 || change.addSeconds != 0)) {
            throw new NetException("invalid", "addBytes and addSeconds need a requestId");
        }
        var old = find(router, device);
        if (options.revision() != -1 && options.revision() != (old == null ? 0 : old.revision)) {
            throw new NetException("stale_revision", "the record has changed since you read it");
        }
        if (options.requestId() != null) room(router, now);
        if (change.noService && change.service()) {
            throw new NetException("invalid", "service is taken away or changed, not both");
        }
        var name = change.name == null ? old == null ? "" : old.name : RouterState.checkName(change.name);
        var address = change.setAddress ? change.address : old == null ? null : old.address;
        boolean blocked = change.blocked != null ? change.blocked : old != null && old.blocked;
        boolean service = !change.noService && (change.service() || old != null && old.service);
        long down = 0;
        long up = 0;
        long bytes = -1;
        long ends = 0;
        int allow = 0;
        if (service) {
            boolean had = old != null && old.service;
            down = change.down != null ? change.down : had ? old.down : 0;
            up = change.up != null ? change.up : had ? old.up : 0;
            bytes = change.bytes != null ? change.bytes : had ? old.bytes : -1;
            ends = change.ends != null ? change.ends : had ? old.ends : 0;
            allow = change.allow != null ? mask(change.allow) : had ? old.allow : ALL;
            checkLimits(down, bytes, ends);
            checkLimits(up, bytes, ends);
            if (change.addBytes != 0) bytes = addBytes(bytes, change.addBytes);
            if (change.addSeconds != 0) ends = addSeconds(ends, change.addSeconds, now);
        }
        var ledger = routers.get(router);
        if (address != null && ledger != null && !device.equals(ledger.reserved.getOrDefault(address, device))) {
            throw new NetException("exists", "that address is reserved for another device");
        }
        boolean set = service || blocked || address != null || !name.isEmpty();
        if (set && ledger != null) limits(ledger, old, name, address, blocked, now);
        // Everything is checked; from here on nothing fails.
        if (ledger == null) {
            ledger = new Ledger();
            routers.put(router, ledger);
        }
        var e = ledger.entries.get(device);
        if (e == null) {
            e = new Entry();
            ledger.entries.put(device, e);
        } else {
            ledger.untrack(device, e);
        }
        e.name = name;
        e.address = address;
        e.blocked = blocked;
        if (!blocked) e.owner = "";
        e.service = service;
        e.down = down;
        e.up = up;
        e.bytes = bytes;
        e.ends = ends;
        e.allow = allow;
        e.revision = ++ledger.revision;
        e.rate[0] = e.rate[1] = 0;
        ledger.track(device, e);
        if (service && ends > now) await(router, device, ends);
        var record = view(device, e);
        if (options.requestId() != null) {
            keep(router, options.requestId(), "device:" + device, change.text(), encode(record), now);
        }
        return new Result(record, options.requestId(), false);
    }

    /** The bounds of one router's records; a service which is over and nothing else makes room. */
    private static void limits(Ledger ledger, Entry old, String name, Ip4 address, boolean blocked, long now) {
        if (!name.isEmpty() && ledger.names >= MAX_NAMES && (old == null || old.name.isEmpty())) {
            throw new NetException("limit", "too many named devices");
        }
        if (address != null && ledger.addresses.size() >= MAX_RESERVATIONS && (old == null || old.address == null)) {
            throw new NetException("limit", "too many reserved addresses");
        }
        if (blocked && ledger.blocked.size() >= MAX_BLOCKED && (old == null || !old.blocked)) {
            throw new NetException("limit", "too many blocked devices");
        }
        if (ledger.set < MAX_RECORDS || old != null && old.set()) return;
        // Only a full table is looked through.
        for (var each = ledger.entries.entrySet().iterator(); each.hasNext();) {
            var row = each.next();
            var e = row.getValue();
            if (e.service && !e.blocked && e.address == null && e.name.isEmpty()
                    && (e.bytes == 0 || e.ends != 0 && now >= e.ends)) {
                ledger.untrack(row.getKey(), e);
                each.remove();
            }
        }
        if (ledger.set >= MAX_RECORDS) throw new NetException("limit", "too many records on this router");
    }

    /** Removes the record with its use; false if there was none. */
    public boolean forget(DeviceId router, DeviceId device) {
        var ledger = routers.get(router);
        var e = ledger == null ? null : ledger.entries.remove(device);
        if (e == null) return false;
        ledger.untrack(device, e);
        ledger.revision++;
        return true;
    }

    /** Whose block follows to other routers; kept with a blocked record. */
    public void owner(DeviceId router, DeviceId device, String owner) {
        var e = find(router, device);
        if (e == null || !e.blocked) return;
        e.owner = owner;
        routers.get(router).blocked.put(device, owner);
    }

    public String owner(DeviceId router, DeviceId device) {
        var e = find(router, device);
        return e == null ? "" : e.owner;
    }

    /** The blocked devices of a router, each with the player its block follows, or "", as they are now. */
    public Map<DeviceId, String> blocked(DeviceId router) {
        var ledger = routers.get(router);
        return ledger == null ? Map.of() : Collections.unmodifiableMap(ledger.blocked);
    }

    /** Lifts one block; the record stays. */
    public void unblock(DeviceId router, DeviceId device) {
        var e = find(router, device);
        if (e == null || !e.blocked) return;
        var ledger = routers.get(router);
        ledger.untrack(device, e);
        e.blocked = false;
        e.owner = "";
        e.revision = ++ledger.revision;
        ledger.track(device, e);
    }

    /** Whether the kept counts and indexes are what a walk of the table gives; for tests. */
    boolean consistent(DeviceId router) {
        var ledger = routers.get(router);
        if (ledger == null) return true;
        var fresh = new Ledger();
        ledger.entries.entrySet().forEach(e -> fresh.track(e.getKey(), e.getValue()));
        return fresh.set == ledger.set && fresh.names == ledger.names && fresh.addresses.equals(ledger.addresses)
                && fresh.reserved.equals(ledger.reserved) && fresh.blocked.equals(ledger.blocked);
    }

    // ---- ends ----

    private void await(DeviceId router, DeviceId device, long at) {
        deadlines.add(new Deadline(at, router, device));
        if (deadlines.size() <= deadlineLimit) return;
        // Replaced ends stay behind until now.
        deadlines.removeIf(d -> !current(d));
        deadlineLimit = Math.max(MAX_RECORDS, 2 * deadlines.size());
    }

    private boolean current(Deadline deadline) {
        var entry = find(deadline.router(), deadline.device());
        return entry != null && entry.service && entry.ends == deadline.at();
    }

    /** When the next service ends, or {@link Long#MAX_VALUE}. */
    public long nextDeadline() {
        while (!deadlines.isEmpty() && !current(deadlines.peek())) deadlines.poll();
        return deadlines.isEmpty() ? Long.MAX_VALUE : deadlines.peek().at();
    }

    /** The services whose time ran out since the last call. Cheap until one is due. */
    public List<Ended> ended(long now) {
        if (deadlines.isEmpty() || deadlines.peek().at() > now) return List.of();
        var out = new ArrayList<Ended>();
        while (!deadlines.isEmpty() && deadlines.peek().at() <= now) {
            var due = deadlines.poll();
            var ended = new Ended(due.router(), due.device());
            if (current(due) && !out.contains(ended)) out.add(ended);
        }
        return out;
    }

    // ---- saving ----

    private static int mask(Set<Kind> kinds) {
        int out = 0;
        for (var kind : kinds) out |= 1 << kind.ordinal();
        return out;
    }

    private static Set<Kind> kinds(int mask) {
        var out = EnumSet.noneOf(Kind.class);
        for (var kind : Kind.values()) if ((mask & 1 << kind.ordinal()) != 0) out.add(kind);
        return Collections.unmodifiableSet(out);
    }

    private static Tree encode(Record r) {
        var tree = new Tree().put("device", r.device().value()).put("name", r.name()).put("blocked", r.blocked() ? 1 : 0)
                .put("service", r.service() ? 1 : 0).put("down", r.down()).put("up", r.up()).put("bytes", r.bytes())
                .put("ends", r.ends()).put("allow", mask(r.allow())).put("revision", r.revision())
                .put("usedDown", r.usedDown()).put("usedUp", r.usedUp()).put("seen", r.lastSeen());
        if (r.address() != null) tree.put("address", r.address().toString());
        return tree;
    }

    private static Record decode(Tree t) {
        return new Record(new DeviceId(t.getLong("device")), t.getString("name"),
                t.has("address") ? Ip4.parse(t.getString("address")) : null, t.getLong("blocked") != 0,
                t.getLong("service") != 0, t.getLong("down"), t.getLong("up"), t.getLong("bytes"), t.getLong("ends"),
                kinds(t.getInt("allow")), t.getLong("revision"), t.getLong("usedDown"), t.getLong("usedUp"),
                t.getLong("seen"));
    }

    /** One router's records, use and receipts, for a router which is taken along. */
    public Tree save(DeviceId router) {
        var ledger = routers.get(router);
        var records = new ArrayList<Tree>();
        var receipts = new ArrayList<Tree>();
        if (ledger != null) {
            // Iterating does not reorder the table: the order kept is the one in which rows are forgotten.
            ledger.entries.entrySet().forEach(e -> {
                var tree = encode(view(e.getKey(), e.getValue()));
                if (!e.getValue().owner.isEmpty()) tree.put("owner", e.getValue().owner);
                records.add(tree);
            });
            for (var r : ledger.receipts.values()) {
                receipts.add(new Tree().put("request", r.requestId()).put("subject", r.subject()).put("hash", r.hash())
                        .put("at", r.at()).put("result", r.result()));
            }
        }
        return new Tree().put("revision", ledger == null ? 0 : ledger.revision).put("records", records)
                .put("receipts", receipts);
    }

    /** Puts back what {@link #save(DeviceId)} gave. */
    public void load(DeviceId router, Tree tree) {
        routers.remove(router);
        var ledger = new Ledger();
        ledger.revision = tree.getLong("revision");
        routers.put(router, ledger);
        for (var t : tree.getTrees("records")) {
            var r = decode(t);
            var e = new Entry();
            e.name = r.name();
            e.address = r.address();
            e.blocked = r.blocked();
            e.owner = t.has("owner") ? t.getString("owner") : "";
            e.service = r.service();
            e.down = r.down();
            e.up = r.up();
            e.bytes = r.bytes();
            e.ends = r.ends();
            e.allow = mask(r.allow());
            e.revision = r.revision();
            e.usedDown = r.usedDown();
            e.usedUp = r.usedUp();
            e.seen = r.lastSeen();
            ledger.entries.put(r.device(), e);
            ledger.track(r.device(), e);
            if (e.service && e.ends != 0) await(router, r.device(), e.ends);
        }
        for (var t : tree.getTrees("receipts")) {
            ledger.receipts.put(t.getString("request"), new Receipt(t.getString("request"), t.getString("subject"),
                    t.getString("hash"), t.getLong("at"), t.getTree("result")));
        }
    }

    public Tree save() {
        var list = new ArrayList<Tree>();
        new TreeMap<>(routers).keySet().forEach(id -> list.add(save(id).put("router", id.value())));
        return new Tree().put("routers", list);
    }

    public void load(Tree tree) {
        routers.clear();
        deadlines.clear();
        if (!tree.has("routers")) return;
        for (var t : tree.getTrees("routers")) load(new DeviceId(t.getLong("router")), t);
    }

    /** Whether anything a player set or paid for is kept for the router. */
    public boolean holds(DeviceId router) {
        var ledger = routers.get(router);
        return ledger != null && (ledger.set > 0 || !ledger.receipts.isEmpty());
    }

    public void forget(DeviceId router) {
        routers.remove(router);
        deadlines.removeIf(d -> d.router().equals(router));
    }
}
