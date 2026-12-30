package dev.trunkline.mod.cell;

import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneReply;
import dev.trunkline.core.phone.SignupRequest;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.gui.phone.page.SimAction;
import dev.trunkline.mod.gui.phone.page.SimView;
import dev.trunkline.mod.identity.SignedCheck;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.persist.Handle;
import dev.trunkline.mod.persist.StorageClass;
import dev.trunkline.mod.persist.WorldStore;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * The SIMs of the world. A phone with a SIM uses the SIM's number; one without behaves as it always did. Moving a
 * SIM never moves app keys, mail, texts, contacts or cookies. Server thread only.
 *
 * <p>The item, and the phone holding it, carry only which SIM and which insertion. The records are
 * {@code data/trunkline/sims.dat}; a record is made when a SIM first gets a number. Each insertion raises the
 * record's generation, so a copy made earlier no longer works; a newer generation than recorded is believed
 * (the world was saved and the record was not).
 *
 * <p>Owner: carrier (internet contract section 8).
 */
public final class Sims {
    /** How long a carrier's pass admits at a mast at most, whatever it says. */
    static final long PASS_MILLIS = 72L * 3600 * 1000;
    private static final int ITERATIONS = 2000;
    private static final int FORMAT = 1;

    private static Sims current;

    private static final class Record {
        int gen;
        /** The phone it is in, or null. */
        UUID phone;
        PhoneConfig config;
        String pass = "";
        /** What the card sets up besides its number. */
        SimSetup setup = SimSetup.NONE;
        /** The next phone which has it sets up what is on it. */
        boolean fresh;
        /** The phone shows what was set up until its holder is done with that page. */
        boolean greet;
    }

    /** What a card shows about itself; no passwords and no account. */
    public record Card(boolean blank, boolean replaced, String number, String domain, String exchange,
            SimSetup setup) {
    }

    private record Attached(int host, UUID sim) {
    }

    private final MinecraftServer server;
    private final Map<UUID, Record> sims = new LinkedHashMap<>();
    private final Map<UUID, Attached> attached = new HashMap<>();
    private final Map<UUID, Long> revisions = new HashMap<>();
    private final Map<UUID, String> problems = new HashMap<>();
    private final Set<UUID> activating = new HashSet<>();
    private final Set<UUID> verifying = new HashSet<>();
    private final SecureRandom random = new SecureRandom();
    private Handle file;
    /** The file exists and cannot be used: nothing is changed and nothing is overwritten. */
    private boolean unreadable;

    private Sims(MinecraftServer server) {
        this.server = server;
    }

    public static Sims get(MinecraftServer server) {
        if (current == null || current.server != server) current = new Sims(server);
        return current;
    }

    public static void stop(MinecraftServer server) {
        if (current != null && current.server == server) current = null;
    }

    private void open() {
        if (file != null) return;
        file = WorldStore.get(server).register("sims", this::write);
        try {
            var tag = file.load();
            if (tag != null) read(tag);
        } catch (RuntimeException e) {
            unreadable = true;
            sims.clear();
            TrunklineMod.LOG.error("Trunkline: data/trunkline/sims.dat cannot be used and is left as it is; SIMs are off", e);
        }
    }

    private CompoundTag write() {
        var list = new ListTag();
        sims.forEach((id, record) -> {
            var tag = new CompoundTag();
            tag.putUUID("id", id);
            tag.putInt("gen", record.gen);
            if (record.phone != null) tag.putUUID("phone", record.phone);
            var config = record.config;
            if (config != null) {
                tag.putString("number", config.number());
                if (config.domain() != null) tag.putString("domain", config.domain());
                if (config.exchange() != null) tag.putString("exchange", config.exchange());
                if (config.account() != null) tag.putString("account", config.account());
                if (config.password() != null) tag.putByteArray("password", config.password());
            }
            if (!record.pass.isEmpty()) tag.putString("pass", record.pass);
            if (!record.setup.equals(SimSetup.NONE)) tag.put("setup", record.setup.save());
            if (record.fresh) tag.putBoolean("fresh", true);
            if (record.greet) tag.putBoolean("greet", true);
            list.add(tag);
        });
        var out = new CompoundTag();
        out.putInt("version", FORMAT);
        out.put("sims", list);
        return out;
    }

    private void read(CompoundTag tag) {
        if (tag.getInt("version") > FORMAT) throw new WorldStore.Unreadable("sims.dat is from a newer version");
        var list = tag.getList("sims", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            var entry = list.getCompound(i);
            var record = new Record();
            record.gen = entry.getInt("gen");
            if (entry.hasUUID("phone")) record.phone = entry.getUUID("phone");
            if (entry.contains("number")) {
                record.config = new PhoneConfig(entry.getString("number"), string(entry, "domain"),
                        string(entry, "exchange"), string(entry, "account"),
                        entry.contains("password") ? entry.getByteArray("password") : null);
            }
            record.pass = entry.getString("pass");
            if (entry.contains("setup", Tag.TAG_COMPOUND)) record.setup = SimSetup.load(entry.getCompound("setup"));
            record.fresh = entry.getBoolean("fresh");
            record.greet = entry.getBoolean("greet");
            sims.put(entry.getUUID("id"), record);
        }
    }

    private static String string(CompoundTag tag, String key) {
        return tag.contains(key) ? tag.getString(key) : null;
    }

    /** Whether this item or phone no longer stands for the SIM: an older copy, or in a second phone. */
    private static boolean stale(Record record, SimCardItem.Ref ref, UUID phone) {
        return record != null && (ref.gen() < record.gen || record.phone != null && !record.phone.equals(phone));
    }

    /** The record the phone may use, or null. */
    private Record usable(UUID phone, ItemStack phoneStack) {
        var ref = phoneStack.get(SimCardItem.SIM);
        if (ref == null) return null;
        open();
        var record = sims.get(ref.simId());
        if (record == null || stale(record, ref, phone)) return null;
        if (ref.gen() > record.gen || record.phone == null) {
            record.gen = ref.gen();
            record.phone = phone;
            file.markDirty();
        }
        return record;
    }

    /** The number settings of the SIM in this phone, or null: then the phone's own apply. */
    public PhoneConfig config(UUID phone, ItemStack phoneStack) {
        var record = usable(phone, phoneStack);
        return record == null ? null : record.config;
    }

    /** Whether a SIM is in the phone, so that new number settings belong to it. */
    public boolean inserted(ItemStack phoneStack) {
        return phoneStack.get(SimCardItem.SIM) != null;
    }

    /** Keeps the number a sign-up or activation gave on the inserted SIM. */
    public void store(UUID phone, ItemStack phoneStack, PhoneConfig config) {
        var ref = phoneStack.get(SimCardItem.SIM);
        if (ref == null) throw new NetException("not_found", "there is no SIM in this phone");
        keep(phone, ref, config);
    }

    /** On disk when this returns: a number which was given out must not be lost. */
    private void keep(UUID phone, SimCardItem.Ref ref, PhoneConfig config) {
        open();
        requireReadable();
        var record = sims.get(ref.simId());
        if (stale(record, ref, phone)) throw new NetException("used", "that SIM was replaced");
        boolean fresh = record == null;
        if (fresh) {
            requireRoom(0);
            record = new Record();
            record.gen = ref.gen();
            record.phone = phone;
            sims.put(ref.simId(), record);
        }
        var before = record.config;
        var pass = record.pass;
        record.config = config;
        record.pass = "";
        if (!file.writeNow()) {
            if (fresh) sims.remove(ref.simId());
            record.config = before;
            record.pass = pass;
            throw new NetException("storage_full", "the SIM could not be saved");
        }
        touched(phone);
    }

    /** Room for one more record, {@code pending} others being promised already. */
    private void requireRoom(int pending) {
        int max = max();
        if (sims.size() + pending >= max) throw new NetException("limit", "this world has its " + max + " SIMs");
        if (!WorldStore.get(server).admits(StorageClass.OWNED_NEW)) {
            throw new NetException("storage_full", "the server is short of disk space");
        }
    }

    private int max() {
        var network = NetworkService.current();
        return network == null ? 2000 : network.config().network.simsMax;
    }

    private void requireReadable() {
        if (unreadable) throw new NetException("data_unreadable", "SIM data cannot be used on this server");
    }

    /**
     * Writes a number and what goes with it onto the card in {@code card} (in a disk drive). Every earlier copy of
     * the card goes dead. On disk when this returns.
     */
    public void write(ItemStack card, PhoneConfig config, SimSetup setup) {
        open();
        requireReadable();
        var ref = card.get(SimCardItem.SIM);
        var id = ref == null ? UUID.randomUUID() : ref.simId();
        var record = sims.get(id);
        // A stale copy is a card of its own: writing it must not end the one it was copied from.
        if (record != null && (ref.gen() < record.gen || record.phone != null)) {
            id = UUID.randomUUID();
            record = null;
        }
        if (record == null) requireRoom(activating.size());
        var next = new Record();
        next.gen = record != null ? record.gen + 1 : ref == null ? 0 : ref.gen();
        next.config = config;
        next.setup = setup;
        next.fresh = true;
        sims.put(id, next);
        if (!file.writeNow()) {
            if (record == null) sims.remove(id);
            else sims.put(id, record);
            throw new NetException("storage_full", "the SIM could not be saved");
        }
        card.set(SimCardItem.SIM, new SimCardItem.Ref(id, next.gen));
        card.set(SimCardItem.LABEL, new SimCardItem.Label(config.number(), setup.name()));
    }

    public Card read(ItemStack card) {
        open();
        requireReadable();
        var ref = card.get(SimCardItem.SIM);
        var record = ref == null ? null : sims.get(ref.simId());
        boolean replaced = record != null && (ref.gen() < record.gen || record.phone != null);
        if (replaced || record == null || record.config == null) {
            return new Card(!replaced, replaced, "", "", "", SimSetup.NONE);
        }
        var config = record.config;
        return new Card(false, false, config.number(), Objects.toString(config.domain(), ""),
                Objects.toString(config.exchange(), ""), record.setup);
    }

    /** Blanks the card in {@code card}; returns the id it had, or null. */
    public UUID erase(ItemStack card) {
        open();
        requireReadable();
        var ref = card.get(SimCardItem.SIM);
        if (ref == null) return null;
        var record = sims.get(ref.simId());
        // A stale copy loses only its own writing.
        if (record != null && ref.gen() >= record.gen && record.phone == null) {
            sims.remove(ref.simId());
            if (!file.writeNow()) {
                sims.put(ref.simId(), record);
                throw new NetException("storage_full", "the SIM could not be saved");
            }
        }
        card.remove(SimCardItem.SIM);
        card.remove(SimCardItem.LABEL);
        return ref.simId();
    }

    /** The label of a written card, or null. */
    SimCardItem.Label label(UUID sim) {
        open();
        var record = sims.get(sim);
        return record == null || record.config == null ? null
                : new SimCardItem.Label(record.config.number(), record.setup.name());
    }

    /**
     * Moves one card into a phone. {@code phone} may be null (a phone which was never carried): the first use of
     * the card then claims it.
     */
    public void insert(ItemStack phoneStack, ItemStack card, UUID phone) {
        if (phoneStack.get(SimCardItem.SIM) != null) throw new NetException("exists", "take the other SIM out first");
        open();
        var ref = card.get(SimCardItem.SIM);
        var id = ref == null ? UUID.randomUUID() : ref.simId();
        var record = sims.get(id);
        if (record != null && stale(record, ref, phone)) {
            throw new NetException("used", "that SIM was replaced; its number is elsewhere");
        }
        int gen = Math.max(ref == null ? 0 : ref.gen(), record == null ? 0 : record.gen) + 1;
        if (record != null) {
            record.gen = gen;
            record.phone = phone;
            record.fresh = record.config != null;
            file.markDirty();
        }
        phoneStack.set(SimCardItem.SIM, new SimCardItem.Ref(id, gen));
        card.shrink(1);
        if (phone != null) touched(phone);
    }

    /**
     * Gives the player back the SIM in this phone if it is blank, so that a written one can go in. A SIM with a
     * number, or one being activated, stays.
     */
    void removeBlank(ServerPlayer player, ItemStack phoneStack) {
        var ref = phoneStack.get(SimCardItem.SIM);
        var phone = CellphoneItem.id(phoneStack);
        open();
        var record = sims.get(ref.simId());
        if (unreadable || record != null && (record.config != null || stale(record, ref, phone))
                || phone != null && activating.contains(phone)) {
            return;
        }
        phoneStack.remove(SimCardItem.SIM);
        var item = new ItemStack(ModContent.SIM_CARD);
        if (record != null) {
            record.phone = null;
            item.set(SimCardItem.SIM, new SimCardItem.Ref(ref.simId(), record.gen));
            file.markDirty();
        }
        if (!player.getInventory().add(item)) player.drop(item, false);
        if (phone != null) touched(phone);
    }

    /** What the SIM newly in this phone sets up, once; else null. */
    public SimSetup take(UUID phone, ItemStack phoneStack) {
        var record = usable(phone, phoneStack);
        if (record == null || !record.fresh || record.config == null) return null;
        record.fresh = false;
        record.greet = true;
        file.markDirty();
        touched(phone);
        return record.setup;
    }

    /** The holder has seen what was set up. */
    public void seen(UUID phone, ItemStack phoneStack) {
        var record = usable(phone, phoneStack);
        if (record == null || !record.greet) return;
        record.greet = false;
        file.markDirty();
        touched(phone);
    }

    /** Whether the page which says what was set up is due. */
    public boolean greeting(UUID phone, ItemStack phoneStack) {
        var record = usable(phone, phoneStack);
        return record != null && record.greet;
    }

    /** The phone came on as {@code host}: send its SIM id with registrations and admit it where its pass allows. */
    public void attached(UUID phone, ItemStack phoneStack, int host) {
        var engine = engine();
        if (engine == null) return;
        var ref = phoneStack.get(SimCardItem.SIM);
        open();
        var record = ref == null ? null : sims.get(ref.simId());
        if (ref == null || stale(record, ref, phone)) {
            detached(phone, host);
            return;
        }
        record = usable(phone, phoneStack);
        var before = attached.put(phone, new Attached(host, ref.simId()));
        if (before != null && !before.equals(attached.get(phone))) clear(engine, before.host());
        engine.phones().sim(host, ref.simId().toString());
        if (record != null && !record.pass.isEmpty()) verify(phone, record.pass);
    }

    /** Whether this card has been registered once, which is when its carrier gave it the pass masts ask for. */
    boolean hasPass(UUID sim) {
        var record = sims.get(sim);
        return record != null && !record.pass.isEmpty();
    }

    public void detached(UUID phone, int host) {
        var before = attached.remove(phone);
        problems.remove(phone);
        var engine = engine();
        if (engine == null) return;
        engine.phones().sim(host, "");
        if (before != null) clear(engine, host);
    }

    private static void clear(NetEngine engine, int host) {
        engine.locked(() -> {
            engine.baseAccess().clearSubscriber(host, CellService.INTERFACE);
            return null;
        });
    }

    private static NetEngine engine() {
        var network = NetworkService.current();
        return network == null ? null : network.engine();
    }

    /** The exchange answered a registration with a pass; checked through {@code SignedCheck}. */
    public void pass(UUID phone, int host, String token) {
        var at = attached.get(phone);
        if (at == null || at.host() != host || token == null || token.isEmpty()) return;
        verify(phone, token);
    }

    private void verify(UUID phone, String token) {
        if (!verifying.add(phone)) return;
        boolean queued = SignedCheck.get(server).check(token, "sim", result -> {
            verifying.remove(phone);
            admit(phone, token, result);
        });
        // A full queue: the next registration brings the pass again.
        if (!queued) verifying.remove(phone);
    }

    private void admit(UUID phone, String token, SignedCheck.Result result) {
        var at = attached.get(phone);
        var engine = engine();
        if (at == null || engine == null) return;
        var record = sims.get(at.sim());
        if (record == null || record.config == null || !result.ok()) return;
        var payload = result.verified().payload();
        var domain = result.verified().issuer();
        if (!domain.equals(record.config.domain()) || !at.sim().toString().equals(payload.get("sim"))
                || !record.config.number().equals(payload.get("number"))
                || !(payload.get("exp") instanceof Long expires)) {
            return;
        }
        long until = Math.min(expires, System.currentTimeMillis() + PASS_MILLIS);
        try {
            engine.locked(() -> {
                engine.baseAccess().setSubscriber(at.host(), CellService.INTERFACE, at.sim(), domain,
                        record.config.number(), until);
                return null;
            });
        } catch (NetException e) {
            problems.put(phone, e.getMessage());
            touched(phone);
            return;
        }
        if (!token.equals(record.pass)) {
            record.pass = token;
            file.markDirty();
        }
    }

    public SimView view(ServerPlayer player, UUID phone, ItemStack phoneStack) {
        open();
        var cells = CellService.current();
        var builtin = "";
        if (cells != null) {
            var own = cells.data(player, phone).config();
            if (own != null) builtin = own.number();
        }
        boolean hasItem = find(player) != null;
        var ref = phoneStack.get(SimCardItem.SIM);
        if (ref == null) return SimView.of(false, hasItem, "none", "", "", "", builtin, "");
        if (unreadable) {
            return SimView.of(true, hasItem, "offline", "", "", "", builtin, "SIM data cannot be used on this server.");
        }
        var record = sims.get(ref.simId());
        var problem = problems.getOrDefault(phone, "");
        if (stale(record, ref, phone)) {
            return SimView.of(true, hasItem, "replaced", "", "", "", builtin,
                    "This SIM was replaced. Its number is elsewhere.");
        }
        if (record == null || record.config == null) {
            if (activating.contains(phone)) problem = "Activating...";
            return SimView.of(true, hasItem, "blank", "", "", "", builtin, problem);
        }
        var config = record.config;
        var state = "active";
        boolean registered = false;
        boolean refused = false;
        var engine = engine();
        int host = cells == null ? -1 : cells.hostId(phone);
        if (engine != null && host >= 0 && config.hasExchange()) {
            var status = engine.phones().status(host);
            registered = status.registered();
            refused = "denied".equals(status.reason());
            if (!status.registered()) {
                state = "offline";
                if (problem.isEmpty()) {
                    var carrier = config.domain() != null ? config.domain() : config.exchange();
                    problem = "denied".equals(status.reason())
                            ? carrier + " refused this SIM. It may have been replaced; ask your carrier."
                            : "No service from " + carrier + ".";
                }
            }
        }
        var domain = Objects.toString(config.domain(), "");
        var exchange = Objects.toString(config.exchange(), "");
        if (!record.greet) {
            return SimView.of(true, hasItem, state, config.number(), domain, exchange, builtin, problem);
        }
        var setup = record.setup;
        boolean waiting = !refused && config.hasExchange() && !registered;
        return new SimView(true, hasItem, state, config.number(), domain, exchange, builtin, refused ? problem : "",
                true, setup.name(), setup.wifi().stream().map(SimSetup.Wifi::name).toList(), setup.home(),
                setup.contacts().stream().map(SimSetup.Contact::name).toList(), waiting);
    }

    private static ItemStack find(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            if (stack.is(ModContent.SIM_CARD)) return stack;
        }
        return null;
    }

    /** May change the phone stack and take or give a SIM item. */
    public void act(ServerPlayer player, UUID phone, ItemStack phoneStack, SimAction action) {
        open();
        requireReadable();
        var cells = CellService.current();
        if (cells == null || engine() == null) throw new NetException("unreachable", "the network is not available");
        // Refuses a phone the player does not carry.
        var data = cells.data(player, phone);
        problems.remove(phone);
        switch (action) {
            case SimAction.Insert ignored -> insert(player, phone, phoneStack);
            case SimAction.Eject ignored -> eject(player, phone, phoneStack);
            case SimAction.Move ignored -> move(player, phone, phoneStack, cells, data.config());
            case SimAction.Activate activate -> activate(phone, phoneStack, cells, activate);
            case SimAction.Done ignored -> seen(phone, phoneStack);
        }
        int host = cells.hostId(phone);
        if (host >= 0) attached(phone, phoneStack, host);
        touched(phone);
    }

    private void insert(ServerPlayer player, UUID phone, ItemStack phoneStack) {
        if (inserted(phoneStack)) throw new NetException("exists", "take the other SIM out first");
        var item = find(player);
        if (item == null) throw new NetException("not_found", "you carry no SIM card");
        insert(phoneStack, item, phone);
    }

    private void eject(ServerPlayer player, UUID phone, ItemStack phoneStack) {
        var ref = phoneStack.get(SimCardItem.SIM);
        if (ref == null) throw new NetException("not_found", "there is no SIM in this phone");
        // The exchange is about to give this SIM its number: taken out now it would be lost with the used code.
        if (activating.contains(phone)) throw new NetException("busy", "still activating");
        var record = sims.get(ref.simId());
        phoneStack.remove(SimCardItem.SIM);
        // A copy of a phone holds no SIM of its own.
        if (stale(record, ref, phone)) throw new NetException("used", "that SIM is in another phone");
        var item = new ItemStack(ModContent.SIM_CARD);
        if (record != null) {
            record.phone = null;
            record.greet = false;
            record.fresh = record.config != null;
            item.set(SimCardItem.SIM, new SimCardItem.Ref(ref.simId(), record.gen));
            if (record.config != null) {
                item.set(SimCardItem.LABEL, new SimCardItem.Label(record.config.number(), record.setup.name()));
            }
            file.markDirty();
        }
        if (!player.getInventory().add(item)) player.drop(item, false);
    }

    private SimCardItem.Ref blank(UUID phone, ItemStack phoneStack) {
        var ref = phoneStack.get(SimCardItem.SIM);
        if (ref == null) throw new NetException("not_found", "insert a SIM first");
        var record = sims.get(ref.simId());
        if (stale(record, ref, phone)) throw new NetException("used", "that SIM was replaced");
        if (record != null && record.config != null) throw new NetException("exists", "this SIM already has a number");
        if (activating.contains(phone)) throw new NetException("busy", "still activating");
        return ref;
    }

    /** The phone's own number goes onto the blank SIM. Written there first, then taken off the phone. */
    private void move(ServerPlayer player, UUID phone, ItemStack phoneStack, CellService cells, PhoneConfig own) {
        var ref = blank(phone, phoneStack);
        if (own == null) throw new NetException("not_found", "this phone has no number of its own");
        keep(phone, ref, own);
        cells.removeNumber(player, phone);
        int host = cells.hostId(phone);
        if (host >= 0) engine().phones().configure(host, own);
    }

    private void activate(UUID phone, ItemStack phoneStack, CellService cells, SimAction.Activate action) {
        var ref = blank(phone, phoneStack);
        var exchange = action.exchange() == null ? "" : action.exchange().strip().toLowerCase(Locale.ROOT);
        var code = action.code() == null ? "" : action.code().replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if (exchange.isEmpty()) throw new NetException("invalid", "name the exchange, such as tel.craft");
        if (!code.matches("[A-Z0-9]{4,24}")) throw new NetException("invalid", "that is not an activation code");
        int host = cells.hostId(phone);
        if (host < 0) throw new NetException("unreachable", "the phone is not on a network");
        // Looked at before the code is sent: an activation code works once.
        if (!sims.containsKey(ref.simId())) requireRoom(activating.size());
        var secret = new byte[16];
        var salt = new byte[16];
        random.nextBytes(secret);
        random.nextBytes(salt);
        var password = HexFormat.of().formatHex(secret).getBytes(StandardCharsets.US_ASCII);
        var request = new SignupRequest("#" + code, salt, ITERATIONS, Crypto.passwordHash(password, salt, ITERATIONS),
                null);
        engine().phones().sim(host, ref.simId().toString());
        engine().phones().signUp(host, exchange, request,
                reply -> server.execute(() -> activated(phone, ref, exchange, password, "#" + code, reply)));
        activating.add(phone);
    }

    private void activated(UUID phone, SimCardItem.Ref ref, String exchange, byte[] password, String asked,
            PhoneReply reply) {
        if (current != this) return;
        activating.remove(phone);
        touched(phone);
        if (!reply.ok()) {
            problems.put(phone, "Activation failed: " + reply.error() + ".");
            return;
        }
        // An exchange which knows no codes takes the code for the wanted name of a new account.
        if (asked.equals(reply.account())) {
            problems.put(phone, "That exchange does not take activation codes.");
            return;
        }
        try {
            var config = new PhoneConfig(reply.number(), reply.domain(), exchange, reply.account(), password);
            keep(phone, ref, config);
            var cells = CellService.current();
            int host = cells == null ? -1 : cells.hostId(phone);
            var engine = engine();
            if (host >= 0 && engine != null) engine.phones().configure(host, config);
        } catch (NetException e) {
            problems.put(phone, e.getMessage());
        }
    }

    private void touched(UUID phone) {
        revisions.merge(phone, 1L, Long::sum);
    }

    public long revision(UUID phone) {
        return revisions.getOrDefault(phone, 0L);
    }
}
