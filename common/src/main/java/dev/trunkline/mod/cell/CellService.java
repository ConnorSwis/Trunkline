package dev.trunkline.mod.cell;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.InterfaceInfo;
import dev.trunkline.core.host.WirelessNetwork;
import dev.trunkline.core.phone.CallInfo;
import dev.trunkline.core.phone.CallOffer;
import dev.trunkline.core.phone.Forward;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneMessage;
import dev.trunkline.core.phone.PhoneNames;
import dev.trunkline.core.phone.PhoneReply;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.core.phone.PhoneStatus;
import dev.trunkline.core.phone.Phones;
import dev.trunkline.core.phone.SignupRequest;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.cell.approve.ApprovalPin;
import dev.trunkline.mod.cell.approve.ConfirmClient;
import dev.trunkline.mod.cell.web.NotifyClient;
import dev.trunkline.mod.cell.web.NotifyTransport;
import dev.trunkline.mod.cell.web.PhoneLink;
import dev.trunkline.mod.cell.web.Senses;
import dev.trunkline.mod.cell.web.WebApps;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import dev.trunkline.mod.gui.phone.page.AppsView;
import dev.trunkline.mod.gui.phone.page.PageView;
import dev.trunkline.mod.gui.phone.page.SimAction;
import dev.trunkline.mod.gui.phone.page.SuggestAction;
import dev.trunkline.mod.gui.phone.page.SuggestView;
import java.util.Objects;
import dev.trunkline.mod.cell.web.Endorsements;
import dev.trunkline.mod.cell.web.PhoneFill;
import dev.trunkline.mod.cell.web.PhoneTools;
import dev.trunkline.mod.cell.web.OwnerKeys;
import dev.trunkline.mod.cell.web.WebUrl;
import dev.trunkline.mod.cell.web.WebTabs;
import dev.trunkline.mod.cell.web.WebPage;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.phone.CallControl;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.voice.VoiceBridge;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ItemStack;

/**
 * The cellphones of the running server. A phone which somebody carries (inventory or cursor) is a host of the
 * in-game network with a wireless interface at that player; one which nobody carries is off. Every action names
 * a player and a phone and is refused unless that player carries it now. Failures throw {@link NetException}.
 * Server thread only.
 */
public final class CellService {
    public static final String INTERFACE = "wlan0";
    /** One player's phones beyond this many stay off. */
    public static final int MAX_PER_PLAYER = 4;
    private static final int RING_EVERY = 30;
    private static final int STATE_EVERY = 5;
    private static final int CHOOSE_EVERY = 10;
    private static final int SIGNUP_ITERATIONS = 2000;

    private static final List<CellListener> LISTENERS = new CopyOnWriteArrayList<>();
    private static CellService current;

    private final class Live {
        final PhoneData data;
        final int host;
        WebTabs tabs;
        ConfirmClient confirm;
        final Endorsements endorsements;
        ServerPlayer player;
        ItemStack stack;

        /** The calls of this phone which are not yet in its recents. */
        final Map<String, Track> tracks = new LinkedHashMap<>();
        /** Calls which were already put there. */
        final ArrayDeque<String> recorded = new ArrayDeque<>();
        /** The calls the voice layer was told its holder takes. */
        final Set<String> bound = new HashSet<>();
        /** Who else was in each call's conference, to announce newcomers. */
        final Map<String, List<CallInfo.Member>> members = new LinkedHashMap<>();
        String announcement = "";
        long announcedAt;
        UUID consenter;
        String ringing;
        String ringKind;
        /** The tick a creative player's phone went out of sight, or -1. */
        long missing = -1;
        /** When this phone last chimed for a message: a burst of them chimes once. */
        long chimed = Long.MIN_VALUE / 2;

        /** The number in effect: the SIM's if one is inserted and has one, else the phone's own. */
        PhoneConfig number;
        /** The SIM last seen in the item, and what Sims had to say about it then. */
        SimCardItem.Ref sim;
        long simRevision;
        String pass = "";
        NotifyClient notices;
        /** Whether the interface had an address at the last tick. */
        boolean networked;

        String signup;
        CellState shown;
        boolean planless;
        final PhoneSetup setup = new PhoneSetup(random, ownerKeys);

        final NetworkChooser chooser = new NetworkChooser();
        NetworkChooser.Id applied;
        /** What was forgotten last, for undo, and whether it was in use. */
        KnownNetworks.Entry forgotten;
        NetworkChooser.Id forgottenInUse;

        Live(PhoneData data, int host) {
            this.data = data;
            this.host = host;
            this.endorsements = new Endorsements(random, ownerKeys);
        }
    }

    private static final class Track {
        String peer;
        boolean outgoing;
        boolean verified;
        boolean answered;
        boolean declined;
        long activeSince;
    }


    /** How long an announcement stays on the screen. */
    private static final int ANNOUNCED_TICKS = 120;

    private record Carried(ServerPlayer player, ItemStack stack) {
    }

    private final NetworkService network;
    private final CellSavedData saved;
    private final PhoneNoise noise = new PhoneNoise();
    private final Random random = new SecureRandom();
    private final OwnerKeys ownerKeys = new OwnerKeys();
    private final Map<UUID, Live> live = new LinkedHashMap<>();
    /** The tabs of each phone, kept while the player who opened them is in the world. */
    private final Map<UUID, Web0> webs = new LinkedHashMap<>();

    private record Web0(UUID player, WebTabs tabs) {
    }

    private final Map<UUID, Integer> hosts = new LinkedHashMap<>();
    private final Map<UUID, Long> revisions = new LinkedHashMap<>();
    /** Outcomes and messages arrive on whichever thread ran the engine last. */
    private final ConcurrentLinkedQueue<Runnable> inbox = new ConcurrentLinkedQueue<>();
    /** Phones whose PIN is being checked: one try at a time. */
    private final Set<UUID> checking = new HashSet<>();
    private int nextHost = Phones.HANDHELD_HOSTS;
    private long now;
    private long looks;
    private long lookedAt = -1;
    /** The phone whose screen is being drawn, or null. */
    private Live reading;

    private CellService(NetworkService network) {
        this.network = network;
        this.saved = CellSavedData.get(network.server());
    }

    /** The service of the running server, or null while networking is off. */
    /** The player name of whoever carries the phone with this network id, or null. */
    public String holder(dev.trunkline.core.addr.DeviceId device) {
        for (var phone : live.values()) {
            if (phone.data.deviceId == device.value() && phone.player != null) {
                return phone.player.getGameProfile().getName();
            }
        }
        return null;
    }

    public static CellService current() {
        var network = NetworkService.current();
        if (network == null || network.engine() == null) return null;
        if (current == null || current.network != network) current = new CellService(network);
        return current;
    }

    static void stopped(MinecraftServer server) {
        if (current != null && current.network.server() == server) current = null;
    }

    public static void listen(CellListener listener) {
        LISTENERS.add(listener);
    }

    public static void unlisten(CellListener listener) {
        LISTENERS.remove(listener);
    }

    private void tell(Consumer<CellListener> event) {
        for (var listener : LISTENERS) event.accept(listener);
    }

    private NetEngine engine() {
        return network.engine();
    }

    private Phones phones() {
        return engine().phones();
    }

    private HostStack host(Live phone) {
        return engine().host(phone.host);
    }

    private void touched(UUID phone) {
        revisions.merge(phone, 1L, Long::sum);
    }

    // ---- who carries what ----

    private static boolean present(ServerPlayer player) {
        return player.isAlive() && !player.isSpectator() && !player.hasDisconnected();
    }

    private static List<ItemStack> cellphones(ServerPlayer player) {
        var out = new ArrayList<ItemStack>();
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            if (stack.getItem() instanceof CellphoneItem) out.add(stack);
        }
        var cursor = player.containerMenu.getCarried();
        if (cursor.getItem() instanceof CellphoneItem) out.add(cursor);
        return out;
    }

    /** The ids of the phones the player carries, in inventory order. */
    public List<UUID> phonesOf(ServerPlayer player) {
        syncForTick();
        var carried = cellphones(player);
        // One which arrived since the look of this tick.
        if (carried.stream().map(CellphoneItem::id).anyMatch(id -> id == null || !live.containsKey(id))) sync();
        return carried.stream().map(CellphoneItem::id)
                .filter(id -> id != null && live.containsKey(id) && live.get(id).player == player).toList();
    }

    /** How often inventories have been looked through, for tests of what a screen costs. */
    public long looks() {
        return looks;
    }

    /**
     * Runs what only reads this phone to draw its screen: what is carried is looked through once, not at every
     * read. Actions of a player never come through here.
     */
    public void reading(ServerPlayer player, UUID id, Runnable view) {
        var before = reading;
        reading = require(player, id);
        try {
            view.run();
        } finally {
            reading = before;
        }
    }

    /** Looks through what everybody carries, unless that was already done in this tick. */
    private void syncForTick() {
        if (lookedAt != network.server().getTickCount()) sync();
    }

    /**
     * The running phone, if this player carries it now; what everybody carries is looked through once a tick, and
     * again only when this player's own inventory no longer agrees with that look.
     */
    private Live held(ServerPlayer player, UUID id) {
        syncForTick();
        var phone = live.get(id);
        if (phone == null || phone.player != player || phone.missing >= 0 || !present(player)
                || cellphones(player).stream().noneMatch(stack -> id.equals(CellphoneItem.id(stack)))) {
            sync();
            phone = live.get(id);
        }
        return phone;
    }

    /** Brings the set of running phones in line with what players carry. */
    private void sync() {
        var directory = saved.directory();
        if (directory == null) return;
        looks++;
        lookedAt = network.server().getTickCount();
        var found = new LinkedHashMap<UUID, List<Carried>>();
        var fresh = new ArrayList<Carried>();
        for (var player : network.server().getPlayerList().getPlayers()) {
            if (!present(player)) continue;
            for (var stack : cellphones(player)) {
                var id = stack.get(CellphoneItem.PHONE_ID);
                var carried = new Carried(player, stack);
                if (id == null) fresh.add(carried);
                else found.computeIfAbsent(id, key -> new ArrayList<>()).add(carried);
            }
        }
        var chosen = new LinkedHashMap<UUID, Carried>();
        found.forEach((id, copies) -> {
            var before = live.get(id);
            var keeper = copies.getFirst();
            if (before != null) {
                keeper = copies.stream().filter(c -> c.stack() == before.stack).findFirst()
                        .orElse(copies.stream().filter(c -> c.player() == before.player).findFirst().orElse(keeper));
            }
            chosen.put(id, keeper);
            // A copied item (creative mode) is a second phone: it starts empty under an id of its own.
            for (var copy : copies) {
                if (copy != keeper && copy.stack() != keeper.stack()) fresh.add(copy);
            }
        });
        for (var carried : fresh) {
            var id = UUID.randomUUID();
            carried.stack().set(CellphoneItem.PHONE_ID, id);
            chosen.put(id, carried);
        }
        long tick = network.server().getTickCount();
        var gone = new ArrayList<UUID>();
        for (var id : List.copyOf(live.keySet())) {
            var phone = live.get(id);
            if (chosen.containsKey(id)) {
                phone.missing = -1;
                continue;
            }
            long since = phone.missing < 0 ? tick : phone.missing;
            if (present(phone.player) && CellRules.lingers(phone.player.isCreative(), since, tick)) {
                phone.missing = since;
                chosen.put(id, new Carried(phone.player, phone.stack));
            } else {
                gone.add(id);
            }
        }
        offline(gone);
        gone.clear();
        var seats = new ArrayList<CellRules.Seat<ServerPlayer>>();
        chosen.forEach((id, carried) -> {
            var phone = live.get(id);
            boolean running = phone != null && phone.player == carried.player();
            seats.add(new CellRules.Seat<>(id, carried.player(), running && !phone.tracks.isEmpty(), running));
        });
        var allowed = CellRules.choose(seats, MAX_PER_PLAYER);
        var arrived = new ArrayList<Live>();
        chosen.forEach((id, carried) -> {
            if (!allowed.contains(id)) {
                gone.add(id);
                return;
            }
            var phone = live.get(id);
            if (phone == null) {
                phone = attach(id, carried.player(), carried.stack());
                if (phone != null) arrived.add(phone);
                return;
            }
            phone.player = carried.player();
            phone.stack = carried.stack();
        });
        offline(gone);
        // All are attached before any is configured, and all are configured before any chooses a network: the
        // network is then worked out once for all who arrived together, not once for each.
        arrived.forEach(this::configure);
        chooseAll(arrived);
    }

    private static NodePos position(ServerPlayer player) {
        var at = player.blockPosition();
        return new NodePos(player.level().dimension().location().toString(), at.getX(), at.getY() + 1, at.getZ());
    }

    /** A phone starts to run: its interface is attached. Null when its data cannot be had. */
    private Live attach(UUID id, ServerPlayer player, ItemStack item) {
        PhoneData data;
        try {
            data = saved.directory().getOrCreate(id);
        } catch (NetException e) {
            return null;
        }
        if (data.deviceId == 0) {
            data.deviceId = engine().newDeviceId().value();
        }
        var phone = new Live(data, hosts.computeIfAbsent(id, key -> nextHost++));
        phone.player = player;
        phone.stack = item;
        var web = webs.get(id);
        if (web == null || !web.player().equals(player.getUUID())) {
            web = new Web0(player.getUUID(), new WebTabs(data.cookies, random, ownerKeys));
            webs.put(id, web);
        }
        phone.tabs = web.tabs();
        secureCookies(phone);
        var stack = engine().host(phone.host);
        stack.start();
        engine().attachWireless(phone.host, INTERFACE, new DeviceId(data.deviceId), position(player));
        return phone;
    }

    /** The rest of starting a phone: its numbers, screens and services. */
    private void configure(Live phone) {
        var data = phone.data;
        var id = data.id;
        var item = phone.stack;
        var player = phone.player;
        var stack = engine().host(phone.host);
        phones().receiveMessages(phone.host, message -> inbox.add(() -> incoming(id, message)));
        // The SIM's id goes with the registration, so it is named before the number is configured.
        phone.sim = item.get(SimCardItem.SIM);
        if (phone.sim != null) {
            sims().attached(id, item, phone.host);
            phone.simRevision = sims().revision(id);
        }
        phone.number = effective(phone);
        data.rebase(phone.number == null ? null : phone.number.domain());
        applyScreen(phone);
        applyForward(phone);
        if (phone.number != null) phones().configure(phone.host, phone.number);
        phone.confirm = new ConfirmClient(NotifyTransport.of(stack, random, ownerKeys), System::currentTimeMillis);
        phone.notices = notices(id, stack);
        live.put(id, phone);
    }

    /**
     * Stops those phones which run. All of them say goodbye before any leaves the network: each one which leaves
     * has the network worked out again at the next packet, which would be once for each phone.
     */
    private void offline(List<UUID> ids) {
        var stopped = new ArrayList<Live>();
        for (var id : ids) {
            var phone = live.remove(id);
            if (phone == null) continue;
            stopped.add(phone);
            if (phone.sim != null) sims().detached(id, phone.host);
            phone.notices.close();
            if (phone.ringing != null) stopRinging(phone);
            phone.tabs.suspend();
            phone.confirm.cancel();
            phone.setup.close();
            phone.endorsements.cancel();
            VoiceBridge.get().release(phone.host);
            // Stopping says goodbye to the other side of a call and fails what was still being sent.
            host(phone).stop();
        }
        for (var phone : stopped) {
            var id = phone.data.id;
            engine().detachNic(phone.host, INTERFACE);
            for (var callId : List.copyOf(phone.tracks.keySet())) record(phone, callId);
            phone.bound.clear();
            touched(id);
        }
    }

    /** For the voice layer: whether this player carries the phone with this host id. */
    public boolean carries(UUID player, int hostId) {
        for (var phone : live.values()) {
            if (phone.host != hostId) continue;
            var online = network.server().getPlayerList().getPlayer(player);
            if (online == null) return false;
            if (cellphones(online).stream().anyMatch(s -> phone.data.id.equals(CellphoneItem.id(s)))) return true;
            // As in sync(): a creative player may be moving it, which must not end the call.
            long tick = network.server().getTickCount();
            return phone.player == online && present(online)
                    && CellRules.lingers(online.isCreative(), phone.missing < 0 ? tick : phone.missing, tick);
        }
        return false;
    }

    /** The host id of a running phone, or -1. */
    public int hostId(UUID phone) {
        var found = live.get(phone);
        return found == null ? -1 : found.host;
    }

    /** The player whose microphone belongs to this phone's call, or null. */
    public UUID consenter(int hostId) {
        return live.values().stream().filter(p -> p.host == hostId).map(p -> p.consenter).findFirst().orElse(null);
    }

    public void open(ServerPlayer player, ItemStack stack) {
        syncForTick();
        var id = CellphoneItem.id(stack);
        var phone = id == null ? null : held(player, id);
        if (phone != null && phone.player == player) {
            tell(l -> l.open(player, id));
        } else {
            var why = whyOff(player, id);
            if (why != null) player.displayClientMessage(why, true);
        }
    }

    /** What to tell somebody whose phone did not open, or null when there is nothing to say. */
    private Component whyOff(ServerPlayer player, UUID id) {
        if (saved.directory() == null) return Component.translatable("gui.trunkline.cell.error.data_unreadable");
        if (cellphones(player).size() > MAX_PER_PLAYER) {
            return Component.translatableWithFallback("gui.trunkline.cell.error.too_many_phones",
                    "Only %s of your phones can be on at once", MAX_PER_PLAYER);
        }
        if (id == null) return null;
        try {
            saved.directory().getOrCreate(id);
        } catch (NetException e) {
            return Component.translatable("gui.trunkline.cell.error.cannot_start", e.getMessage());
        }
        return null;
    }

    /** Opens the screen of a phone the player carries, as using it would (the banner's key). */
    public void show(ServerPlayer player, UUID id) {
        require(player, id);
        tell(l -> l.open(player, id));
    }

    private Live require(ServerPlayer player, UUID id) {
        if (saved.directory() == null) throw new NetException("data_unreadable", "cellphone data cannot be used");
        if (reading != null && reading.player == player && reading.data.id.equals(id)) return reading;
        var phone = held(player, id);
        if (phone == null || phone.player != player || phone.missing >= 0) {
            throw new NetException("not_held", "you do not carry that phone");
        }
        return phone;
    }

    // ---- tick ----

    void tick() {
        now = network.server().getTickCount();
        sync();
        webs.values().removeIf(w -> network.server().getPlayerList().getPlayer(w.player()) == null);
        if (now % 1200 == 0) noise.prune(now);
        // All choose before any moves: what they pick and where they went are then worked out in one rebuild.
        if (now % CHOOSE_EVERY == 0) chooseAll(List.copyOf(live.values()));
        // All move before any is looked at, so that those which change network this tick cost one rebuild.
        for (var phone : live.values()) {
            try {
                engine().moveWireless(phone.host, INTERFACE, position(phone.player));
            } catch (RuntimeException e) {
                TrunklineMod.LOG.error("Cellphone {} could not be moved", phone.data.id, e);
            }
        }
        // One phone's trouble must not stop the others from ringing and loading.
        for (var task = inbox.poll(); task != null; task = inbox.poll()) {
            try {
                task.run();
            } catch (RuntimeException e) {
                TrunklineMod.LOG.error("A cellphone event failed", e);
            }
        }
        for (var phone : List.copyOf(live.values())) {
            try {
                tick(phone);
            } catch (RuntimeException e) {
                failed(phone, e);
            }
        }
    }

    private void failed(Live phone, RuntimeException e) {
        TrunklineMod.LOG.error("The tick of cellphone {} failed", phone.data.id, e);
        // A page which cannot be processed would otherwise fail again every tick.
        phone.tabs.active().cancel();
    }

    /**
     * Every phone decides before any is switched. A switch leaves the network to be worked out again at the next
     * look, so one which came between two decisions would cost a rebuild for each phone.
     */
    private void chooseAll(List<Live> phones) {
        var decided = new LinkedHashMap<Live, Runnable>();
        for (var phone : phones) {
            try {
                decided.put(phone, decide(phone));
            } catch (RuntimeException e) {
                failed(phone, e);
            }
        }
        decided.forEach((phone, apply) -> {
            try {
                apply.run();
            } catch (RuntimeException e) {
                failed(phone, e);
            }
        });
    }

    private void tick(Live phone) {
        silenceStranger(phone);
        track(phone);
        if (phone.consenter != null) bind(phone);
        ring(phone);
        if (phone.tabs.active().tick(now)) touched(phone.data.id);
        secureSite(phone);
        if (phone.confirm.tick(now)) answered(phone);
        setUp(phone);
        var wlan = wlan(host(phone));
        followSim(phone);
        setUpFromSim(phone);
        boolean networked = wlan != null && wlan.up() && wlan.address() != null;
        if (networked && !phone.networked) phone.notices.refresh();
        phone.networked = networked;
        phone.notices.tick(now);
        if (now % STATE_EVERY == 0 && !LISTENERS.isEmpty()) {
            var state = snapshot(phone);
            // Service runs out, or is bought, with nothing else changing: the screen must hear of it too.
            boolean planless = wlan != null && wlan.restricted();
            if (!same(state, phone.shown) || planless != phone.planless) {
                phone.planless = planless;
                phone.shown = state;
                tell(l -> l.changed(phone.player, phone.data.id));
            }
        }
    }

    /** A confirmation moved on. Once the site has taken the answer, the phone goes where it says. */
    private void answered(Live phone) {
        var question = phone.confirm.question();
        if (question.state().equals("done")) {
            var tab = phone.tabs.active();
            // A holder who has gone on to another site is not dragged back.
            if (question.host().equals(secureHost(tab.shown()))) {
                if (question.next().isEmpty()) tab.hurry();
                else tab.navigate(host(phone), "https://" + question.host() + question.next(), now);
            }
        }
        touched(phone.data.id);
    }

    /** Looks up who vouches for the secure site on screen. */
    private void secureSite(Live phone) {
        var host = secureHost(phone.tabs.active().shown());
        if (host != null && (!phone.endorsements.needs(host)
                || WebApps.get(network.server()).takeFetch(now))) {
            phone.endorsements.want(host(phone), host, now);
        }
        if (phone.endorsements.tick(now)) touched(phone.data.id);
    }

    /** The host of a page which arrived over a proven connection, or null. */
    private static String secureHost(WebPage page) {
        if (page == null || page.error() != null) return null;
        var url = WebUrl.parse(page.url());
        return url != null && url.secure() ? url.host() : null;
    }

    /** Ignoring the running call timer, which the screen counts itself. */
    private static boolean same(CellState a, CellState b) {
        if (b == null) return false;
        var call = a.call() == null ? null : new CellState.Call(a.call().state(), a.call().callId(), a.call().peer(),
                a.call().peerName(), a.call().peerAddress(), a.call().outgoing(), a.call().muted(),
                a.call().speaker(), a.call().consented(), b.call() == null ? 0 : b.call().seconds(),
                a.call().voice(), a.call().reason(), a.call().verified());
        return new CellState(a.phone(), a.number(), a.domain(), a.exchange(), a.registered(), a.online(),
                a.address(), a.network(), a.kind(), a.signal(), a.carrier(), a.unread(), call, a.signup(),
                a.settings(),
                a.revision()).equals(b);
    }

    /** Rings for the call which wants an answer, or the offer which wants one. */
    private void ring(Live phone) {
        var calls = phones().calls(phone.host);
        var offers = phones().offers(phone.host);
        var incoming = calls.stream().filter(c -> c.state() == PhoneState.RINGING_IN).findFirst().orElse(null);
        String id = null;
        String kind = null;
        String who = null;
        boolean verified = false;
        if (incoming != null) {
            var handover = offers.stream().anyMatch(o -> incoming.callId().equals(o.newCallId()));
            id = incoming.callId();
            kind = handover ? "offer" : incoming.waiting() ? "waiting" : "call";
            who = incoming.peer();
            verified = incoming.verified();
        } else if (!offers.isEmpty()) {
            var offer = offers.getFirst();
            id = offer.offerId();
            kind = "offer";
            who = offer.by();
            var from = calls.stream().filter(c -> c.callId().equals(offer.callId())).findFirst().orElse(null);
            verified = from != null && from.verified();
        }
        if (id == null) {
            if (phone.ringing != null) stopRinging(phone);
            return;
        }
        if (!id.equals(phone.ringing)) {
            if (phone.ringing != null) stopRinging(phone);
            phone.ringing = id;
            phone.ringKind = kind;
            // Calls come straight from the other phone: only a signature vouches for the name it gives.
            var caller = CellRules.banner(phone.data, who, verified);
            var callId = id;
            var as = kind;
            tell(l -> l.ringing(phone.player, phone.data.id, callId, caller, true, as));
            if (!kind.equals("call")) {
                sound(phone, SoundEvents.NOTE_BLOCK_CHIME);
                if (kind.equals("offer")) pingOthers(phone);
            }
        }
        if (kind.equals("call") && now % RING_EVERY == 0) {
            var tone = ringtone(phone.data.settings().ringtone());
            sound(phone, tone);
            ringOthers(phone, tone);
        } else if (kind.equals("waiting") && now % (3 * RING_EVERY) == 0) {
            sound(phone, SoundEvents.NOTE_BLOCK_CHIME);
        }
    }

    private void stopRinging(Live phone) {
        var callId = phone.ringing;
        var kind = phone.ringKind;
        phone.ringing = null;
        tell(l -> l.ringing(phone.player, phone.data.id, callId, "", false, kind));
    }

    private static Holder<SoundEvent> ringtone(int index) {
        return switch (index) {
            case 1 -> SoundEvents.NOTE_BLOCK_CHIME;
            case 2 -> SoundEvents.NOTE_BLOCK_FLUTE;
            case 3 -> SoundEvents.NOTE_BLOCK_XYLOPHONE;
            case 4 -> SoundEvents.NOTE_BLOCK_GUITAR;
            case 5 -> SoundEvents.NOTE_BLOCK_PLING;
            default -> SoundEvents.NOTE_BLOCK_BELL;
        };
    }

    /** What the holder hears. In silent mode a low soft buzz, and nothing for anybody else. */
    private void sound(Live phone, Holder<SoundEvent> sound) {
        if (!phone.data.settings().silent()) {
            phone.player.playNotifySound(sound.value(), SoundSource.PLAYERS, 1.0F, 1.5F);
        } else if (noise.allow(phone.player.getUUID(), PhoneNoise.Kind.BUZZ, ticks())) {
            phone.player.playNotifySound(SoundEvents.NOTE_BLOCK_BASS.value(), SoundSource.PLAYERS, 0.25F, 0.55F);
        }
    }

    /** The ringtone at the holder, for players about 16 blocks around. The holder has it already. */
    private void ringOthers(Live phone, Holder<SoundEvent> tone) {
        others(phone, tone, PhoneNoise.Kind.RING, 1.0F, 1.5F);
    }

    /** A short quiet ping at the holder: a text or a notice has come. */
    private void pingOthers(Live phone) {
        others(phone, SoundEvents.NOTE_BLOCK_CHIME, PhoneNoise.Kind.PING, 0.35F, 1.7F);
    }

    private void others(Live phone, Holder<SoundEvent> sound, PhoneNoise.Kind kind, float volume, float pitch) {
        var player = phone.player;
        if (phone.data.settings().silent() || !noise.allow(player.getUUID(), kind, ticks())) return;
        player.serverLevel().playSound(player, player.getX(), player.getY(), player.getZ(), sound.value(),
                SoundSource.PLAYERS, volume, pitch);
    }

    private long ticks() {
        return network.server().getTickCount();
    }

    /** Sound for something which arrived: the holder's chime, and the quiet ping for those around. */
    private void arrived(Live phone) {
        sound(phone, SoundEvents.NOTE_BLOCK_CHIME);
        pingOthers(phone);
    }

    private static boolean ongoing(PhoneState state) {
        return state == PhoneState.DIALING || state == PhoneState.RINGING_OUT || state == PhoneState.RINGING_IN
                || state == PhoneState.ACTIVE;
    }

    /** Consent belongs to the person who gave it: a phone which changed hands is silent again. */
    private void silenceStranger(Live phone) {
        if (phone.player.getUUID().equals(phone.consenter)) return;
        if (phones().calls(phone.host).stream().noneMatch(c -> c.consented())) return;
        phones().revokeAllConsent(phone.host);
        VoiceBridge.get().release(phone.host);
        phone.bound.clear();
        phone.consenter = null;
    }

    /** Follows the calls of a phone so that each ends up in the recents exactly once. */
    private void track(Live phone) {
        var calls = phones().calls(phone.host);
        var status = phones().status(phone.host);
        var present = new HashSet<String>();
        for (var call : calls) present.add(call.callId());
        for (var call : calls) {
            var track = phone.tracks.get(call.callId());
            if (track == null) {
                // Both dialled each other: the surviving id is still the holder's own call.
                var mine = phone.tracks.entrySet().stream().filter(e -> !present.contains(e.getKey())
                        && CellRules.sameCall(e.getValue().outgoing, e.getValue().answered, status))
                        .map(Map.Entry::getKey).findFirst().orElse(null);
                if (mine != null && call.callId().equals(status.callId())) {
                    track = phone.tracks.remove(mine);
                } else {
                    track = new Track();
                    track.peer = call.peer();
                    track.outgoing = "out".equals(call.direction());
                    track.verified = call.verified();
                }
                phone.tracks.put(call.callId(), track);
            }
            if (call.state() == PhoneState.ACTIVE && !track.answered) {
                track.answered = true;
                track.activeSince = now;
            }
            announce(phone, call);
        }
        // A call which failed at once was never listed.
        var ended = status.callId();
        if (ended != null && !present.contains(ended) && !phone.tracks.containsKey(ended)
                && !phone.recorded.contains(ended)) {
            var track = new Track();
            track.peer = status.peer();
            track.outgoing = "out".equals(status.direction());
            track.verified = status.verified();
            phone.tracks.put(ended, track);
        }
        for (var callId : List.copyOf(phone.tracks.keySet())) {
            if (!present.contains(callId)) record(phone, callId);
        }
        phone.members.keySet().retainAll(present);
        if (present.isEmpty() && phone.consenter != null) {
            phone.consenter = null;
            phone.bound.clear();
            VoiceBridge.get().release(phone.host);
        }
    }

    /** A newcomer to a conference is announced with a sound and a line, before the voice layer carries them. */
    private void announce(Live phone, CallInfo call) {
        // The host's own members are calls of this phone; a member is told who the others are.
        // A name the person here dialled is their own word; anybody else's claim is shown as one.
        var names = !call.hosting() ? call.members()
                : call.conference() && call.state() == PhoneState.ACTIVE ? List.of(new CallInfo.Member(call.peer(),
                        call.verified())) : List.<CallInfo.Member>of();
        var before = phone.members.put(call.callId(), names);
        // By count: a second participant under a name already listed is a newcomer too.
        var known = new ArrayList<>(before == null ? List.<CallInfo.Member>of() : before);
        for (var member : names) {
            if (known.remove(member) || call.state() != PhoneState.ACTIVE) continue;
            var who = call.hosting() && "out".equals(call.direction())
                    ? CellRules.banner(phone.data, member.name())
                    : CellRules.banner(phone.data, member.name(), member.verified());
            phone.announcement = who;
            phone.announcedAt = now;
            sound(phone, SoundEvents.NOTE_BLOCK_CHIME);
            tell(l -> l.told(phone.player, phone.data.id, "joined", who, ""));
        }
    }

    private void record(Live phone, String callId) {
        var track = phone.tracks.remove(callId);
        if (track == null) return;
        phone.recorded.add(callId);
        while (phone.recorded.size() > 8) phone.recorded.removeFirst();
        phone.bound.remove(callId);
        if (track.peer == null) return;
        int seconds = track.answered ? (int) ((now - track.activeSince) / 20) : 0;
        phone.data.addRecent(track.peer, track.outgoing, track.answered, epoch(), seconds, track.verified);
        touched(phone.data.id);
        if (!track.outgoing && !track.answered) {
            if (!track.declined) phone.data.missedCall();
            var kind = track.declined ? "declined" : "missed";
            var who = CellRules.banner(phone.data, track.peer, track.verified);
            var peer = phone.data.normalise(track.peer);
            tell(l -> l.told(phone.player, phone.data.id, kind, who, peer));
        }
    }

    /** Tells the voice layer of every call its holder has agreed to and it does not know of yet. */
    private void bind(Live phone) {
        var agreed = phones().calls(phone.host).stream()
                .filter(c -> c.consented() && c.state() != PhoneState.RINGING_IN).map(CallInfo::callId).toList();
        phone.bound.retainAll(agreed);
        for (var callId : agreed) {
            if (phone.bound.add(callId)) pickUp(phone, callId);
        }
    }

    private static long epoch() {
        return System.currentTimeMillis() / 1000;
    }

    // ---- state ----

    public CellState state(ServerPlayer player, UUID id) {
        return snapshot(require(player, id));
    }

    /**
     * Whether the joined network lets this phone reach nothing until it has service: "" if not, else the page it
     * offers, or "-" when it names none.
     */
    public String signUpPage(ServerPlayer player, UUID id) {
        var info = wlan(host(require(player, id)));
        if (info == null || !info.restricted()) return "";
        return info.portal() == null || info.portal().isEmpty() ? "-" : info.portal();
    }

    private static InterfaceInfo wlan(HostStack host) {
        return host.interfaces().stream().filter(i -> i.name().equals(INTERFACE)).findFirst().orElse(null);
    }

    private WirelessNetwork joined(Live phone) {
        return survey(phone).stream().filter(WirelessNetwork::joined).findFirst().orElse(null);
    }

    private CellState snapshot(Live phone) {
        var data = phone.data;
        var config = phone.number;
        var status = phones().status(phone.host);
        var info = wlan(host(phone));
        var address = info != null && info.up() && info.address() != null ? info.address().address().toString() : null;
        var wifi = joined(phone);
        CellState.Call call = null;
        if (status.callId() != null) {
            call = new CellState.Call(status.state().code(), status.callId(), data.normalise(status.peer()),
                    data.nameOf(status.peer()),
                    status.peerAddress() == null ? null : status.peerAddress().toString(),
                    "out".equals(status.direction()), status.muted(), VoiceBridge.get().speaker(phone.host),
                    status.consented(),
                    seconds(phone, status),
                    phones().voiceStatusOf(phone.host), status.reason(), status.verified());
        }
        return new CellState(data.id, config == null ? null : config.number(), config == null ? null : config.domain(),
                config == null ? null : config.exchange(), status.registered() && address != null, address != null, address,
                wifi == null ? null : wifi.ssid(), wifi == null ? null : wifi.kind(), wifi == null ? 0 : wifi.signal(),
                wifi == null ? null : wifi.carrier(), data.unread(), call, phone.signup, data.settings(),
                revisions.getOrDefault(data.id, 0L));
    }

    private int seconds(Live phone, PhoneStatus status) {
        var track = phone.tracks.get(status.callId());
        return status.state() == PhoneState.ACTIVE && track != null && track.answered
                ? (int) ((now - track.activeSince) / 20) : 0;
    }

    // ---- network ----

    /** A network remembered by the phone, as its screen may know it: without the password. */
    public record Known(int id, String ssid, String kind, boolean password, boolean auto, boolean changed,
            boolean inRange, boolean connected, int signal) {
    }

    private List<WirelessNetwork> survey(Live phone) {
        return engine().surveyWireless(phone.host, INTERFACE);
    }

    private static NetworkChooser.Id idOf(WirelessNetwork network) {
        return new NetworkChooser.Id(network.ssid(), network.kind(), network.owner());
    }

    /** What names a network in {@link #join}: its owner is not sent to screens. */
    public static String ref(WirelessNetwork network) {
        return Integer.toHexString(idOf(network).hashCode());
    }

    private String access(Live phone, NetworkChooser.Id id, String key) {
        return engine().wirelessAccess(phone.host, INTERFACE, id.ssid(), id.kind(), id.owner(), key);
    }

    private KnownNetworks.Verdict judge(Live phone, WirelessNetwork network) {
        var id = idOf(network);
        var verdict = phone.data.wifi().judge(id, network.locked(), network.signal(), key -> access(phone, id, key));
        // Only a weak signal changes the choice, so only then is the router asked about.
        if (network.signal() >= NetworkChooser.RESTRICTED_SIGNAL
                || !engine().wirelessNeedsPlan(phone.host, INTERFACE, id.ssid(), id.kind(), id.owner())) {
            return verdict;
        }
        return new KnownNetworks.Verdict(verdict.candidate().plan(true), verdict.entry(), verdict.key(),
                verdict.broken());
    }

    private boolean busy(Live phone) {
        return !phones().calls(phone.host).isEmpty() || phone.tabs.active().loading()
                || "pending".equals(phone.signup)
                || phone.data.messages().stream().anyMatch(m -> m.state() == PhoneData.Delivery.SENDING);
    }

    /** Puts the phone on the network it should use now. */
    private void choose(Live phone) {
        decide(phone).run();
    }

    /** Looks at what is in range and decides, switching nothing: what is returned does the switching. */
    private Runnable decide(Live phone) {
        var verdicts = new LinkedHashMap<NetworkChooser.Id, KnownNetworks.Verdict>();
        for (var network : survey(phone)) {
            var verdict = judge(phone, network);
            if (verdict.broken()) {
                phone.data.wifi().changed(verdict.entry());
                touched(phone.data.id);
                tell(l -> l.passwordChanged(phone.player, phone.data.id, network.ssid()));
                verdict = judge(phone, network);
            }
            verdicts.put(idOf(network), verdict);
        }
        var id = phone.chooser.step(phone.player.server.getTickCount(),
                verdicts.values().stream().map(KnownNetworks.Verdict::candidate).toList(),
                engine().wirelessServed(phone.host, INTERFACE), busy(phone));
        var verdict = id == null ? null : verdicts.get(id);
        // Out of range while something runs: the interface stays set as it is.
        if (id != null && verdict == null) return () -> { };
        return () -> {
            if (id == null) {
                engine().pickWireless(phone.host, INTERFACE, "", "", "none", "");
            } else {
                engine().pickWireless(phone.host, INTERFACE, id.ssid(), verdict.key(), id.kind(), id.owner());
                if (!id.equals(phone.applied) && verdict.entry() != null) {
                    phone.data.wifi().used(verdict.entry(), id.kind(), id.owner());
                }
            }
            phone.applied = id;
        };
    }

    /** The networks in range; those of different owners are listed apart. */
    public List<WirelessNetwork> networks(ServerPlayer player, UUID id) {
        return survey(require(player, id));
    }

    /**
     * Why a network which admits by carrier does not take this phone: "" if it does or asks for a key instead,
     * "no_sim", "sim_new" (the card was never registered, so it has no pass yet) or "not_served".
     */
    public String carrierRefusal(ServerPlayer player, UUID id, WirelessNetwork network) {
        var phone = require(player, id);
        if (!network.locked() || !engine().wirelessByCarrier(phone.host, INTERFACE, network.ssid(), network.kind(),
                network.owner())) return "";
        if (phone.sim == null) return "no_sim";
        return sims().hasPass(phone.sim.simId()) ? "not_served" : "sim_new";
    }

    /** Joins the network of this name, preferring Wi-Fi; see {@link #join(ServerPlayer, UUID, String, String, String)}. */
    public void join(ServerPlayer player, UUID id, String ssid, String key) {
        join(player, id, "", ssid, key);
    }

    /**
     * Joins a network by hand and remembers it. {@code ref} is {@link #ref} of the one meant, or "" for whichever
     * of this name the key fits. {@code key} is "" for an open network or to use the saved password. Wrong keys
     * are rate limited and not saved.
     */
    public void join(ServerPlayer player, UUID id, String ref, String ssid, String key) {
        var phone = require(player, id);
        var given = key == null ? "" : key;
        var found = survey(phone).stream()
                .filter(n -> ref == null || ref.isEmpty() ? n.ssid().equals(ssid) : ref(n).equals(ref))
                .sorted((a, b) -> a.kind().equals(b.kind()) ? b.signal() - a.signal() : a.kind().equals("ap") ? -1 : 1)
                .toList();
        if (found.isEmpty()) throw new NetException("not_found", "no network of that name is in range");
        var network = found.stream()
                .filter(n -> access(phone, idOf(n), given.isEmpty() ? judge(phone, n).key() : given).equals("ok"))
                .findFirst().orElse(found.getFirst());
        connect(phone, network, given);
    }

    private void connect(Live phone, WirelessNetwork network, String key) {
        var target = idOf(network);
        var known = phone.data.wifi().find(target.ssid(), target.kind(), target.owner());
        boolean saved = key.isEmpty() && known != null && network.locked();
        String used;
        try {
            used = engine().joinWireless(phone.host, INTERFACE, target.ssid(), target.kind(), target.owner(),
                    saved ? known.key() : key);
        } catch (NetException e) {
            if (saved && e.code.equals("denied") && known.kind().equals(target.kind())
                    && access(phone, target, known.key()).equals("wrong_key")) {
                phone.data.wifi().changed(known);
                touched(phone.data.id);
            }
            throw e;
        }
        phone.data.wifi().remember(target.ssid(), target.kind(), target.owner(), used);
        phone.chooser.pick(target, phone.player.server.getTickCount());
        phone.applied = target;
        touched(phone.data.id);
    }

    /** Joins a remembered network which is in range, with the saved password. */
    public void connectKnown(ServerPlayer player, UUID id, int known) {
        var phone = require(player, id);
        var entry = entry(phone, known);
        var network = survey(phone).stream().filter(n -> entry.matches(n.ssid(), n.owner()))
                .sorted((a, b) -> a.kind().equals(entry.kind()) ? -1 : b.kind().equals(entry.kind()) ? 1 : 0)
                .findFirst().orElseThrow(() -> new NetException("not_found", "that network is not in range"));
        connect(phone, network, "");
    }

    /** Ends a choice made by hand: the phone picks again by itself. */
    public void leave(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        phone.chooser.automatic();
        choose(phone);
        touched(id);
    }

    /** Whether the network in use was chosen by hand. */
    public boolean manual(ServerPlayer player, UUID id) {
        return require(player, id).chooser.manual();
    }

    public List<Known> knownNetworks(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        var around = survey(phone);
        var used = around.stream().filter(WirelessNetwork::joined).findFirst().orElse(null);
        var inUse = used == null ? null : phone.data.wifi().find(used.ssid(), used.kind(), used.owner());
        return phone.data.wifi().entries().stream().map(e -> {
            var near = around.stream().filter(n -> e.matches(n.ssid(), n.owner())).toList();
            return new Known(e.id(), e.ssid(), e.kind(), !e.key().isEmpty(), e.auto(), e.changed(), !near.isEmpty(),
                    inUse != null && inUse.id() == e.id(),
                    near.stream().mapToInt(WirelessNetwork::signal).max().orElse(0));
        }).toList();
    }

    private static KnownNetworks.Entry entry(Live phone, int known) {
        var entry = phone.data.wifi().entry(known);
        if (entry == null) throw new NetException("not_found", "no such network");
        return entry;
    }

    /** Forgets a remembered network; {@link #restoreNetwork} undoes the last one. */
    public void forgetNetwork(ServerPlayer player, UUID id, int known) {
        var phone = require(player, id);
        var entry = entry(phone, known);
        phone.forgottenInUse = null;
        for (var network : survey(phone)) {
            if (!entry.matches(network.ssid(), network.owner())) continue;
            var target = idOf(network);
            if (target.equals(phone.chooser.current())) phone.forgottenInUse = target;
            phone.chooser.skip(target);
        }
        phone.forgotten = phone.data.wifi().forget(known);
        choose(phone);
        touched(id);
    }

    public void restoreNetwork(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        var entry = phone.forgotten;
        if (entry == null) throw new NetException("not_found", "nothing to restore");
        phone.forgotten = null;
        phone.data.wifi().restore(entry);
        for (var network : survey(phone)) {
            if (entry.matches(network.ssid(), network.owner())) phone.chooser.unskip(idOf(network));
        }
        var before = phone.forgottenInUse;
        if (before != null) {
            survey(phone).stream().filter(n -> idOf(n).equals(before)).findFirst()
                    .ifPresent(n -> connect(phone, n, ""));
        }
        choose(phone);
        touched(id);
    }

    /** Whether a remembered network may be joined without being asked. */
    public void autoConnect(ServerPlayer player, UUID id, int known, boolean on) {
        var phone = require(player, id);
        entry(phone, known);
        phone.data.wifi().auto(known, on);
        choose(phone);
        touched(id);
    }

    public void joinOpenNetworks(ServerPlayer player, UUID id, boolean on) {
        var phone = require(player, id);
        phone.data.wifi().openNetworks(on);
        choose(phone);
        touched(id);
    }

    // ---- number ----

    /**
     * Gets a number in one step from {@code exchange} (a domain or address), or if it is null or empty from
     * the carrier of the network in use. The outcome appears in {@link CellState#signup} and
     * {@link CellState#number}. The password is made up here and never shown.
     */
    public void signUp(ServerPlayer player, UUID id, String exchange, String name) {
        var phone = require(player, id);
        var taken = sims().inserted(phone.stack) ? sims().config(id, phone.stack) : phone.data.config();
        if (taken != null) throw new NetException("exists", "this phone already has a number");
        if ("pending".equals(phone.signup)) throw new NetException("in_use", "still asking");
        var chosen = exchange == null ? "" : exchange.strip().toLowerCase(java.util.Locale.ROOT);
        if (chosen.isEmpty()) {
            var wifi = joined(phone);
            if (wifi == null || wifi.carrier() == null) {
                throw new NetException("no_carrier", "this network announces no carrier: name an exchange");
            }
            chosen = wifi.carrier();
        }
        var secret = new byte[16];
        var salt = new byte[16];
        random.nextBytes(secret);
        random.nextBytes(salt);
        var password = HexFormat.of().formatHex(secret).getBytes(StandardCharsets.US_ASCII);
        var request = new SignupRequest(null, salt, SIGNUP_ITERATIONS,
                Crypto.passwordHash(password, salt, SIGNUP_ITERATIONS),
                name == null || name.isBlank() ? null : name.strip());
        var spec = chosen;
        var card = phone.stack.get(SimCardItem.SIM);
        phones().signUp(phone.host, spec, request,
                reply -> inbox.add(() -> signedUp(id, spec, password, card, reply)));
        phone.signup = "pending";
    }

    /** {@code card} is the SIM which was in the phone when the number was asked for, or null. */
    private void signedUp(UUID id, String exchange, byte[] password, SimCardItem.Ref card, PhoneReply reply) {
        var phone = live.get(id);
        var data = saved.directory().get(id);
        if (phone != null) phone.signup = reply.ok() ? null : reply.error();
        if (!reply.ok() || data == null) return;
        try {
            var config = new PhoneConfig(reply.number(), reply.domain(), exchange, reply.account(), password);
            if (card != null && phone != null && card.equals(phone.stack.get(SimCardItem.SIM))) {
                if (sims().config(id, phone.stack) != null) return;
                try {
                    sims().store(id, phone.stack, config);
                    applyNumber(phone, effective(phone));
                    return;
                } catch (NetException e) {
                    // The account exists now: the phone keeps it rather than losing it.
                    if (data.config() != null) throw e;
                    phone.signup = e.code;
                }
            }
            if (data.config() != null) {
                if (phone != null && card != null) phone.signup = "sim_gone";
                return;
            }
            data.builtin(config);
            if (phone != null) applyNumber(phone, effective(phone));
            else data.rebase(config.domain());
        } catch (NetException e) {
            if (phone != null) phone.signup = e.code;
        }
    }

    /**
     * Sets the number by hand (an account made by the exchange's operator). A null password keeps the stored one
     * if the account is unchanged. {@code domain}, {@code exchange} and {@code account} may be null. With a SIM
     * inserted the number is kept on the SIM.
     */
    public void setNumber(ServerPlayer player, UUID id, String number, String domain, String exchange,
            String account, String password) {
        var phone = require(player, id);
        var old = phone.number;
        var secret = password == null || password.isEmpty() ? null : password.getBytes(StandardCharsets.UTF_8);
        var next = new PhoneConfig(number, blank(domain), blank(exchange), blank(account), secret);
        if (secret == null && old != null && old.accountName().equals(next.accountName())) {
            next = new PhoneConfig(number, next.domain(), next.exchange(), next.account(), old.password());
        }
        keepNumber(phone, next);
        phone.signup = null;
    }

    /** Where new number settings go: onto the SIM inserted, else into the phone. */
    private void keepNumber(Live phone, PhoneConfig next) {
        if (sims().inserted(phone.stack)) sims().store(phone.data.id, phone.stack, next);
        else phone.data.builtin(next);
        applyNumber(phone, effective(phone));
    }

    /** Puts a number (or none) on the phone's host. */
    private void applyNumber(Live phone, PhoneConfig next) {
        phone.number = next;
        phones().configure(phone.host, next);
        phone.data.rebase(next == null ? null : next.domain());
        applyScreen(phone);
        applyForward(phone);
        touched(phone.data.id);
    }

    /** The SIM's number settings if one is inserted and has them, else the phone's own. */
    private PhoneConfig effective(Live phone) {
        if (sims().inserted(phone.stack)) {
            var config = sims().config(phone.data.id, phone.stack);
            if (config != null) return config;
        }
        return phone.data.config();
    }

    /** Keeps the number in step with the SIM in the item. A phone which never had one costs nothing. */
    private void followSim(Live phone) {
        // A creative player's phone which is out of sight for a moment keeps what it had.
        if (phone.missing >= 0) return;
        var ref = phone.stack.get(SimCardItem.SIM);
        if (ref == null && phone.sim == null) return;
        var id = phone.data.id;
        boolean slow = now % CHOOSE_EVERY == 0;
        boolean changed = !Objects.equals(ref, phone.sim) || sims().revision(id) != phone.simRevision
                // A newer insertion elsewhere replaces this one without anything changing here.
                || slow && effective(phone) != phone.number;
        if (changed) {
            if (ref != null) sims().attached(id, phone.stack, phone.host);
            else sims().detached(id, phone.host);
            phone.sim = ref;
            phone.simRevision = sims().revision(id);
            phone.pass = "";
            var next = effective(phone);
            if (next != phone.number) applyNumber(phone, next);
            touched(id);
        }
        if (slow && ref != null) {
            var token = phones().pass(phone.host);
            if (token != null && !token.isEmpty() && !token.equals(phone.pass)) {
                phone.pass = token;
                sims().pass(id, phone.host, token);
            }
        }
    }

    /** Applies what a SIM newly in the phone carries, all at once. */
    private void setUpFromSim(Live phone) {
        if (phone.missing >= 0 || phone.sim == null) return;
        var setup = sims().take(phone.data.id, phone.stack);
        if (setup != null) apply(phone, setup);
    }

    private void apply(Live phone, SimSetup setup) {
        var data = phone.data;
        for (var network : setup.wifi()) {
            data.wifi().remember(network.name(), "", "", network.password());
        }
        if (!setup.home().isEmpty()) {
            try {
                data.home(setup.home());
            } catch (NetException e) {
                TrunklineMod.LOG.debug("The home page of a SIM was not taken: {}", e.getMessage());
            }
        }
        for (var contact : setup.contacts()) {
            if (data.contacts().stream().anyMatch(c -> c.number().equals(contact.number()))) continue;
            try {
                data.saveContact(new PhoneData.Contact(0, contact.name(), contact.number(), ""));
            } catch (NetException e) {
                // A full address book keeps what the player put there.
                TrunklineMod.LOG.debug("A contact of a SIM was not taken: {}", e.getMessage());
            }
        }
        if (!setup.apps().isEmpty()) WebApps.get(network.server()).suggest(data.id, setup.apps());
        // A network which was left by hand must not keep the card's networks from being joined.
        choose(phone);
        touched(data.id);
    }

    /** Whether the page saying what a SIM set up should open with the phone. */
    public boolean simGreeting(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        followSim(phone);
        setUpFromSim(phone);
        return phone.sim != null && sims().greeting(id, phone.stack);
    }

    private Sims sims() {
        return Sims.get(network.server());
    }

    /** The number in effect for a carried phone, or null. */
    public PhoneConfig number(ServerPlayer player, UUID id) {
        return require(player, id).number;
    }

    /** Whether the number in effect is a SIM's. */
    public boolean simNumber(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        return sims().inserted(phone.stack) && sims().config(id, phone.stack) != null;
    }

    private static String blank(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }

    /** Removes the phone's own number; a SIM's stays on the SIM. */
    public void removeNumber(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        phone.data.builtin(null);
        phone.signup = null;
        applyNumber(phone, effective(phone));
    }

    /**
     * Makes a phone new again: its number, contacts, history, mail, faxes, cookies, keys, PIN, web apps
     * and known networks go. A SIM inserted stays in it, with its number.
     */
    public void reset(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        if (!phones().calls(phone.host).isEmpty()) throw new NetException("busy", "end the call first");
        if (checking.contains(id)) throw new NetException("pin_busy", "still checking");
        // The other stores first: if one refuses, nothing on the phone has been touched.
        WebApps.get(network.server()).forget(id);
        phone.confirm.cancel();
        phone.setup.close();
        phone.endorsements.cancel();
        phone.notices.close();
        phone.tabs.suspend();
        phone.data.reset();

        phone.tabs = new WebTabs(phone.data.cookies, random, ownerKeys);
        webs.put(id, new Web0(phone.player.getUUID(), phone.tabs));
        secureCookies(phone);
        phone.notices = notices(id, host(phone));
        phone.signup = null;
        phone.forgotten = null;
        phone.forgottenInUse = null;
        phone.applied = null;
        applyNumber(phone, effective(phone));
        phone.chooser.automatic();
        engine().pickWireless(phone.host, INTERFACE, "", "", "none", "");
        choose(phone);
    }

    public void settings(ServerPlayer player, UUID id, PhoneData.Settings settings) {
        require(player, id).data.settings(settings);
    }

    // ---- calls ----

    /** The holder's own action gave consent: hand the call to the voice layer, or close the microphone. */
    private void pickUp(Live phone, String callId) {
        if (!VoiceBridge.get().pickUp(phone.host, callId, phone.consenter, null)) {
            phones().revokeConsent(phone.host, callId);
            phone.bound.remove(callId);
        }
    }

    /**
     * A click of the holder on one of the phone's calls ({@link CallControl}); false if that call is gone or has
     * changed. Call it only for a native action of this player.
     */
    public boolean control(ServerPlayer player, UUID id, PhoneAction action) {
        var phone = require(player, id);
        if (action instanceof PhoneAction.Dial dial) {
            var to = PhoneNames.parse(dial.target());
            // A bare number is of an exchange, and a phone without a number has none.
            if (phone.number == null && to != null && to.address() == null && to.domain() == null) {
                throw new NetException("no_number", "get a number first");
            }
        }
        // What somebody else agreed to on this phone does not pass to whoever clicks now.
        silenceStranger(phone);
        track(phone);
        if (action instanceof PhoneAction.Decline declined && phone.tracks.get(declined.callId()) != null) {
            phone.tracks.get(declined.callId()).declined = true;
        }
        phone.consenter = player.getUUID();
        boolean done = CallControl.apply(phones(), phone.host, action);
        track(phone);
        if (phone.consenter != null) bind(phone);
        return done;
    }

    public String dial(ServerPlayer player, UUID id, String target) {
        control(player, id, new PhoneAction.Dial(target == null ? "" : target.strip()));
        return phones().status(require(player, id).host).callId();
    }

    /** {@code callId} is the call the player was shown. */
    public boolean answer(ServerPlayer player, UUID id, String callId) {
        return control(player, id, new PhoneAction.Answer(callId));
    }

    public boolean decline(ServerPlayer player, UUID id, String callId) {
        return control(player, id, new PhoneAction.Decline(callId));
    }

    /** Takes up a call whose microphone is closed, for example after the phone changed hands. */
    public boolean resume(ServerPlayer player, UUID id, String callId) {
        var phone = require(player, id);
        boolean done = control(player, id, new PhoneAction.Resume(callId));
        // Asked again for one call, so tell the voice layer even if it was told before.
        if (done) {
            phone.bound.remove(callId);
            bind(phone);
        }
        return done;
    }

    /** Ends the call in front, or a conference this phone hosts. */
    public void hangup(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        phones().hangup(phone.host);
        track(phone);
    }

    public void mute(ServerPlayer player, UUID id, boolean muted) {
        phones().mute(require(player, id).host, muted);
    }

    /** Speakerphone: the other side is heard where the holder stands. */
    public boolean speaker(ServerPlayer player, UUID id, boolean on) {
        var phone = require(player, id);
        return VoiceBridge.get().setSpeaker(phone.host, player.getUUID(), on);
    }

    /** Every call of this phone, the one in front first. */
    public List<CallInfo> calls(ServerPlayer player, UUID id) {
        return phones().calls(require(player, id).host);
    }

    public List<CallOffer> offers(ServerPlayer player, UUID id) {
        return phones().offers(require(player, id).host);
    }

    /** Who was last announced as joining, or "". */
    public String announcement(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        return now - phone.announcedAt < ANNOUNCED_TICKS ? phone.announcement : "";
    }

    /** Whether the exchange has confirmed the forwarding this phone asks for. */
    public boolean forwardConfirmed(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        var confirmed = phones().confirmedForward(phone.host);
        return confirmed != null && phone.data.forwardMode() != PhoneData.FORWARD_OFF;
    }

    private void applyScreen(Live phone) {
        var id = phone.data.id;
        phones().screen(phone.host, phone.data.screen(
                (from, verified) -> inbox.add(() -> silenced(id, from, verified))));
    }

    /** A call do not disturb turned away: it never rang, but it shows as missed. */
    private void silenced(UUID id, String from, boolean verified) {
        var data = saved.directory().get(id);
        if (data == null) return;
        data.addRecent(from, false, false, epoch(), 0, verified);
        data.missedCall();
        touched(id);
    }

    private void applyForward(Live phone) {
        var data = phone.data;
        phones().setForward(phone.host, data.forwardMode() == PhoneData.FORWARD_OFF ? null
                : new Forward(data.forwardTo(), data.forwardMode() == PhoneData.FORWARD_ALWAYS));
    }

    public void block(ServerPlayer player, UUID id, String number, boolean on) {
        var phone = require(player, id);
        phone.data.block(number, on);
        applyScreen(phone);
        touched(id);
    }

    public void doNotDisturb(ServerPlayer player, UUID id, boolean on) {
        var phone = require(player, id);
        phone.data.doNotDisturb(on);
        applyScreen(phone);
        touched(id);
    }

    public void forwardCalls(ServerPlayer player, UUID id, String to, int mode) {
        var phone = require(player, id);
        phone.data.forward(to, mode);
        applyForward(phone);
        touched(id);
    }

    public void seenMissed(ServerPlayer player, UUID id) {
        require(player, id).data.seenMissed();
    }

    // ---- messages ----

    public List<PhoneData.Message> messages(ServerPlayer player, UUID id) {
        return require(player, id).data.messages();
    }

    public List<PhoneData.Message> conversation(ServerPlayer player, UUID id, String peer) {
        return require(player, id).data.conversation(peer);
    }

    /** Returns the message as stored; its state changes to delivered, stored or failed later. */
    public PhoneData.Message send(ServerPlayer player, UUID id, String to, String text) {
        var phone = require(player, id);
        var target = to == null ? "" : to.strip();
        if (PhoneNames.parse(target) == null) {
            throw new NetException("invalid", "send to a number, number@domain or ip:10.0.1.7");
        }
        PhoneData.checkText(text);
        var message = phone.data.addOutgoing(UUID.randomUUID().toString(), target, text, epoch());
        transmit(phone, message);
        touched(id);
        return phone.data.message(message.key());
    }

    private void transmit(Live phone, PhoneData.Message message) {
        var id = phone.data.id;
        var key = message.key();
        var to = PhoneNames.parse(message.peer());
        if (phone.number == null && to != null && to.address() == null && to.domain() == null) {
            phone.data.deliveryOf(key, PhoneData.Delivery.FAILED, "no_number");
            return;
        }
        try {
            // On the wire the time is in milliseconds, as computers count it.
            phones().sendMessage(phone.host, message.id(), message.peer(), message.text(), message.at() * 1000,
                    reply -> inbox.add(() -> outcome(id, key, reply)));
        } catch (NetException e) {
            phone.data.deliveryOf(key, PhoneData.Delivery.FAILED, e.code);
        }
    }

    private void outcome(UUID id, int key, PhoneReply reply) {
        var data = saved.directory().get(id);
        if (data == null) return;
        var state = !reply.ok() ? PhoneData.Delivery.FAILED
                : "stored".equals(reply.state()) ? PhoneData.Delivery.STORED : PhoneData.Delivery.DELIVERED;
        data.deliveryOf(key, state, reply.ok() ? "" : reply.error());
        touched(id);
    }

    private void incoming(UUID id, PhoneMessage message) {
        var data = saved.directory().get(id);
        if (data == null) return;
        long at = epoch();
        long sent = message.sentAt() / 1000;
        if (sent <= at && sent > at - 8 * 24 * 3600) at = sent;
        if (!data.addIncoming(message.id(), message.from(), message.text(), at, message.fromExchange(),
                message.source().toString(), message.verified())) {
            return;
        }
        touched(id);
        var phone = live.get(id);
        if (phone == null) return;
        long tick = phone.player.server.getTickCount();
        if (tick - phone.chimed >= 40) {
            phone.chimed = tick;
            arrived(phone);
        }
        var from = CellRules.banner(data, message.from());
        var peer = data.normalise(message.from());
        tell(l -> l.message(phone.player, id, peer, from, message.text(), message.verified()));
    }

    public void deleteMessage(ServerPlayer player, UUID id, int key) {
        require(player, id).data.deleteMessage(key);
        touched(id);
    }

    public void deleteConversation(ServerPlayer player, UUID id, String peer) {
        require(player, id).data.deleteConversation(peer);
        touched(id);
    }

    public void markRead(ServerPlayer player, UUID id, String peer) {
        if (require(player, id).data.markRead(peer)) touched(id);
    }

    // ---- contacts, recents, bookmarks ----

    public List<PhoneData.Contact> contacts(ServerPlayer player, UUID id) {
        return require(player, id).data.contacts();
    }

    /** Creates (contact id 0) or changes a contact. */
    public PhoneData.Contact saveContact(ServerPlayer player, UUID id, PhoneData.Contact contact) {
        var saved = require(player, id).data.saveContact(contact);
        touched(id);
        return saved;
    }

    public void deleteContact(ServerPlayer player, UUID id, int contact) {
        require(player, id).data.deleteContact(contact);
        touched(id);
    }

    public List<PhoneData.Recent> recents(ServerPlayer player, UUID id) {
        return require(player, id).data.recents();
    }

    public void deleteRecent(ServerPlayer player, UUID id, int recent) {
        require(player, id).data.deleteRecent(recent);
        touched(id);
    }

    public List<PhoneData.Bookmark> bookmarks(ServerPlayer player, UUID id) {
        return require(player, id).data.bookmarks();
    }

    public PhoneData.Bookmark saveBookmark(ServerPlayer player, UUID id, PhoneData.Bookmark bookmark) {
        var saved = require(player, id).data.saveBookmark(bookmark);
        touched(id);
        return saved;
    }

    public void moveBookmark(ServerPlayer player, UUID id, int bookmark, int by) {
        require(player, id).data.moveBookmark(bookmark, by);
        touched(id);
    }

    public void deleteBookmark(ServerPlayer player, UUID id, int bookmark) {
        require(player, id).data.deleteBookmark(bookmark);
        touched(id);
    }

    /** What the phone stores, for the player who carries it now. */
    public PhoneData data(ServerPlayer player, UUID id) {
        return require(player, id).data;
    }

    // ---- web apps, pages and suggestions ----

    /** Cookies of a secure site are dropped when the site has a new owner. */
    private void secureCookies(Live phone) {
        var apps = WebApps.get(network.server());
        var id = phone.data.id;
        phone.tabs.origin((site, key, holds) -> apps.owner(id, site, key, holds));
        phone.tabs.keeper(url -> apps.kept(id, url));
    }

    private NotifyClient notices(UUID id, HostStack host) {
        return new NotifyClient(WebApps.get(network.server()), id, host, (of, appId, app, title) -> {
            var phone = live.get(of);
            if (phone == null) return;
            arrived(phone);
            // The banner's line is "App: title", and a tap on it opens that app.
            tell(l -> l.told(phone.player, of, "notice", app + ": " + title, appId));
            touched(of);
        });
    }

    /** The holder is looking at their apps: ask their sites now. */
    public void refreshNotices(ServerPlayer player, UUID id) {
        require(player, id).notices.refresh();
    }

    /** A click on the SIM page. */
    public void sim(ServerPlayer player, UUID id, SimAction action) {
        var phone = require(player, id);
        if (!phones().calls(phone.host).isEmpty()) throw new NetException("busy", "end the call first");
        try {
            sims().act(player, id, phone.stack, action);
        } finally {
            // Also after a failure: what is in the item is what counts.
            followSim(phone);
            setUpFromSim(phone);
        }
    }

    /** A click on the Apps page. */
    public void apps(ServerPlayer player, UUID id, AppsAction action) {
        var phone = require(player, id);
        var apps = WebApps.get(network.server());
        AppsAction passed = switch (action) {
            case AppsAction.Look look -> look(phone, look);
            case AppsAction.Link link -> {
                requirePage(phone, link.page(), "trunkline:notify?code=" + link.code());
                yield new AppsAction.Link(link.page(), link.code());
            }
            default -> action;
        };
        var removed = action instanceof AppsAction.Remove remove
                ? apps.view(player, id, false).apps().stream().filter(a -> a.id().equals(remove.id()))
                        .map(AppsView.App::host).findFirst().orElse(null)
                : null;
        var offered = apps.offered(id);
        var url = apps.act(player, id, host(phone), passed);
        if (removed != null) phone.data.cookies.removeHost(removed);
        if (url != null) {
            var wlan = wlan(host(phone));
            var kept = wlan != null && wlan.up() && wlan.address() != null ? null : apps.kept(id, url);
            // Without a signal the kept page opens at once.
            if (kept == null || !phone.tabs.active().showKept(kept)) navigate(player, id, url);
            phone.tabs.active().app(WebUrl.parse(url).host());
        }
        // The store which offered the app learns the holder's answer to its own offer, and nothing else.
        if (action instanceof AppsAction.Take || action instanceof AppsAction.Dismiss) {
            var shown = phone.tabs.active().shown();
            var back = WebApps.storeReturn(offered, shown == null ? "" : shown.url(),
                    action instanceof AppsAction.Take);
            if (back != null) navigate(player, id, back);
        }
        if (action instanceof AppsAction.Take || action instanceof AppsAction.Link) phone.notices.refresh();
        touched(id);
    }

    // ---- the tools of an installed app's page ----

    /** The installed app whose page is on screen, and what it may do now; null for any other page. */
    private record AppPage(String id, int allowed) {
    }

    private AppPage appPage(Live phone) {
        var browser = phone.tabs.active();
        var host = secureHost(browser.shown());
        if (host == null || WebUrl.parse(browser.shown().url()).port() != 443) return null;
        var apps = WebApps.get(network.server());
        int allowed = apps.access(phone.data.id, host, browser.pageKey());
        return allowed < 0 ? null : new AppPage(apps.installed(phone.data.id, host).id(), allowed);
    }

    /** Opens another {@code <section>} of the page on screen; the site is not asked. */
    public void appScreen(ServerPlayer player, UUID id, String target) {
        var phone = require(player, id);
        if (phone.tabs.active().toScreen(target)) touched(id);
    }

    /**
     * A tap on a phone action of an installed app's page: {@code action} as filled in, {@code fields} those of its form.
     * The permission is read now, so that one switched off while the page is open holds.
     */
    public void appAct(ServerPlayer player, UUID id, String action, Map<String, String> fields) {
        var phone = require(player, id);
        var app = appPage(phone);
        var act = PhoneTools.act(action, fields);
        if (act == null) throw new NetException("invalid", "that is not something a phone does");
        if (app == null || (app.allowed() & act.needs()) != act.needs()) {
            throw new NetException("denied", "this app may not do that");
        }
        if (!AppTools.offers(phone.tabs.active().shown(), act.verb())) {
            throw new NetException("page_changed", "that page is no longer shown");
        }
        AppTools.act(this, player, id, WebApps.get(network.server()), app.id(), act);
        touched(id);
    }

    /** The page really is the one on screen and, if it names an app or a "then" path, really carries that link. */
    private AppsAction.Look look(Live phone, AppsAction.Look look) {
        var shown = requirePage(phone, look.page(), null);
        if (!look.app().isEmpty() || !look.then().isEmpty()) {
            var carried = phone.tabs.active().shown().blocks().stream().flatMap(b -> b.spans().stream())
                    .map(s -> PhoneLink.parse(s.link()))
                    .anyMatch(l -> l != null && l.kind() == PhoneLink.Kind.INSTALL && l.first().equals(look.app())
                            && l.second().equals(look.then()));
            if (!carried) throw new NetException("page_changed", "that page is no longer shown");
        }
        return new AppsAction.Look(shown, look.app(), look.then());
    }

    /**
     * The address of the secure page on screen, if it is on the host of {@code page} and offers the link
     * {@code wanted} (null: any page of it). A packet cannot act for a page the holder is not on.
     */
    private String requirePage(Live phone, String page, String wanted) {
        var shown = phone.tabs.active().shown();
        var host = secureHost(shown);
        var asked = page == null ? null : WebUrl.parse(page);
        if (host == null || asked == null || !asked.secure() || !asked.host().equals(host)
                || wanted != null && shown.blocks().stream().flatMap(b -> b.spans().stream())
                        .noneMatch(s -> wanted.equals(s.link()))) {
            throw new NetException("page_changed", "that page is no longer shown");
        }
        return shown.url();
    }

    /** A click on the suggestions; nothing suggested takes effect by itself. */
    public void suggest(ServerPlayer player, UUID id, SuggestAction action) {
        var phone = require(player, id);
        var data = phone.data;
        switch (action) {
            case SuggestAction.SetHome set -> data.home(set.url());
            case SuggestAction.Dismiss dismiss ->
                data.dismiss(dismiss.kind(), suggested(suggestions(phone), dismiss.kind()));
            case SuggestAction.Use use -> {
                var value = suggested(suggestions(phone), use.kind());
                switch (use.kind()) {
                    case "home" -> data.home(value);
                    case "search" -> data.searchEngine(value);
                    // Follow whatever the server names, now and later.
                    case "server" -> data.searchEngine("");
                    default -> navigate(player, id, value);
                }
            }
        }
        touched(id);
    }

    private static String suggested(SuggestView view, String kind) {
        var value = switch (kind == null ? "" : kind) {
            case "home" -> view.home();
            case "search" -> view.search();
            case "directory" -> view.directory();
            case "server" -> view.serverSearch();
            default -> "";
        };
        if (value.isEmpty()) throw new NetException("not_found", "nothing is suggested");
        return value;
    }

    private SuggestView suggestions(Live phone) {
        var data = phone.data;
        var suggestion = engine().suggestionFor(new DeviceId(data.deviceId));
        var web = network.config().web;
        var home = suggestion.home().isEmpty() ? Objects.toString(web.homepage, "") : suggestion.home();
        return new SuggestView(offered(data, "home", home), offered(data, "search", suggestion.search()),
                offered(data, "directory", suggestion.directory()),
                offered(data, "server", Objects.toString(web.searchEngine, "")), data.home(), data.searchEngine());
    }

    /** The suggestion, unless the holder turned it down or it is too long to be one. */
    private static String offered(PhoneData data, String kind, String value) {
        return value.length() > PhoneData.MAX_URL - 16 || data.dismissed(kind, value) ? "" : value;
    }

    /**
     * One of the pages "sim", "apps" or "suggest" as it is now, or null for another name.
     * {@code notices}: the list of app notices is on screen.
     */
    public PageView page(ServerPlayer player, UUID id, String page, boolean notices) {
        var phone = require(player, id);
        return switch (page) {
            case "sim" -> sims().view(player, id, phone.stack);
            case "apps" -> WebApps.get(network.server()).view(player, id, notices);
            case "suggest" -> suggestions(phone);
            default -> null;
        };
    }

    // ---- confirm ----

    public ConfirmClient.Question question(ServerPlayer player, UUID id) {
        return require(player, id).confirm.question();
    }

    /** The server tick the text of the question on screen arrived. */
    public long questionReadyAt(ServerPlayer player, UUID id) {
        return require(player, id).confirm.readyAt();
    }

    public boolean hasPin(ServerPlayer player, UUID id) {
        return require(player, id).data.hasPin();
    }

    /** Seconds until the PIN may be tried again, or 0. */
    public int pinWait(ServerPlayer player, UUID id) {
        return require(player, id).data.pinWait(System.currentTimeMillis());
    }

    /**
     * The holder tapped a {@code trunkline:confirm} link on {@code page}. The phone asks the app's own site what to
     * confirm: only for an installed app, on its own secure page, under the owner it was installed under.
     */
    public void openConfirm(ServerPlayer player, UUID id, String page, String request) {
        var phone = require(player, id);
        var shown = requirePage(phone, page, "trunkline:confirm?id=" + request);
        var url = WebUrl.parse(shown);
        var app = WebApps.get(network.server()).installed(id, url.host());
        if (app == null || url.port() != 443) throw new NetException("not_installed", "install this app first");
        var tab = phone.tabs.active();
        if (app.newOwner() || !app.keyHash().equals(tab.pageKey())) {
            throw new NetException("revoked", "this site has a new owner");
        }
        phone.confirm.open(app.id(), app.name(), app.host(), app.keyHash(), request, network.server().getTickCount());
        touched(id);
    }

    /**
     * The holder's tap on the sheet of this request. Only the screen of the player carrying the phone calls this;
     * it is in no public API and no program can reach it. A "yes" needs the PIN, if one is set: then true is
     * returned and {@code done} is told later, on the server thread, null or why not.
     */
    public boolean answerConfirm(ServerPlayer player, UUID id, String request, boolean yes, String pin,
            Consumer<String> done) {
        var phone = require(player, id);
        // A request which is gone does not cost a try.
        var onSheet = phone.confirm.answerable(request);
        if (!yes || !phone.data.hasPin()) {
            sign(phone, request, yes);
            return false;
        }
        // Only what was on the sheet when the PIN was typed: not the same request fetched again since.
        checkPin(player, phone, pin, null, (now2, salt, hash) -> {
            if (now2.confirm.question() != onSheet) throw new NetException("expired", "that request is gone");
            sign(now2, request, true);
        }, done);
        return true;
    }

    private void sign(Live phone, String request, boolean yes) {
        var asked = phone.confirm.answerable(request);
        var apps = WebApps.get(network.server());
        var app = apps.installed(phone.data.id, asked.host());
        if (app == null || app.newOwner() || !app.id().equals(asked.app()) || !app.keyHash().equals(asked.keyHash())) {
            throw new NetException("revoked", "that app is gone or has a new owner");
        }
        phone.confirm.answer(request, yes, apps.key(phone.data.id, app.id()), network.server().getTickCount());
        touched(phone.data.id);
    }

    /** The sheet left the screen. An answer already given still goes; a question not answered is dropped. */
    public void closeConfirm(UUID id) {
        var phone = live.get(id);
        if (phone != null && !phone.confirm.question().state().equals("sending")) phone.confirm.cancel();
    }

    // ---- authorities and the PIN ----

    /**
     * Sets, changes or (with an empty {@code next}) removes the PIN. {@code current} is asked for when there is
     * one. {@code done} is told later, as for {@link #answerConfirm}.
     */
    public void setPin(ServerPlayer player, UUID id, String current, String next, Consumer<String> done) {
        var phone = require(player, id);
        boolean remove = next.isEmpty();
        if (!remove && !ApprovalPin.wellFormed(next)) throw new NetException("pin_format", "4 to 8 digits");
        if (remove && !phone.data.hasPin()) throw new NetException("pin_changed", "no PIN is set");
        checkPin(player, phone, current, remove ? null : next, (now, salt, hash) -> {
            if (remove) now.data.removePin();
            else now.data.setPin(salt, hash);
        }, done);
    }

    /** For a forgotten PIN, without it: the PIN goes together with every app's key. */
    public void resetPin(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        phone.confirm.cancel();
        WebApps.get(network.server()).dropKeys(id);
        phone.data.removePin();
        touched(id);
    }

    private interface PinPassed {
        void run(Live phone, byte[] salt, byte[] hash);
    }

    /** Checks {@code pin}, if one is set, and hashes {@code next}, if given, off the server thread. */
    private void checkPin(ServerPlayer player, Live phone, String pin, String next, PinPassed then,
            Consumer<String> done) {
        var id = phone.data.id;
        if (checking.contains(id)) throw new NetException("pin_busy", "still checking");
        boolean asked = phone.data.hasPin();
        if (asked && pin.isEmpty()) throw new NetException("pin_needed", "type your PIN");
        if (asked && !ApprovalPin.wellFormed(pin)) throw new NetException("pin_wrong", "wrong PIN");
        var record = asked ? phone.data.tryPin(System.currentTimeMillis()) : null;
        var salt = next == null ? null : ApprovalPin.salt();
        checking.add(id);
        try {
            ApprovalPin.HASHING.execute(() -> {
                boolean right = record == null || ApprovalPin.matches(pin, record.salt(), record.hash());
                var hash = right && next != null ? ApprovalPin.hash(next, salt) : null;
                inbox.add(() -> {
                    checking.remove(id);
                    try {
                        var now = require(player, id);
                        if (record == null ? now.data.hasPin() : !now.data.pinIs(record)) {
                            throw new NetException("pin_changed", "the PIN has changed");
                        }
                        if (!right) {
                            boolean wait = now.data.pinWait(System.currentTimeMillis()) > 0;
                            throw new NetException(wait ? "pin_wait" : "pin_wrong", "wrong PIN");
                        }
                        now.data.pinPassed();
                        then.run(now, salt, hash);
                        touched(id);
                        done.accept(null);
                    } catch (NetException e) {
                        touched(id);
                        done.accept(e.code);
                    }
                });
            });
        } catch (RejectedExecutionException e) {
            checking.remove(id);
            throw new NetException("pin_busy", "try again");
        }
        touched(id);
    }

    /** Who vouches for the page on screen, trusted or not. */
    public List<Endorsements.Voucher> vouchers(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        var host = secureHost(phone.tabs.active().shown());
        return host == null ? List.of() : phone.endorsements.of(host);
    }

    public List<String> trusted(ServerPlayer player, UUID id) {
        return require(player, id).data.trusted();
    }

    public void trust(ServerPlayer player, UUID id, String authority) {
        require(player, id).data.trust(authority);
        touched(id);
    }

    public void distrust(ServerPlayer player, UUID id, String authority) {
        require(player, id).data.distrust(authority);
        touched(id);
    }

    /** The tab on screen ({@code page} is null on the start page and before the first load), and all tabs. */
    public record Web(WebPage page, String address, boolean loading, boolean canBack, boolean canForward, int tab,
            List<WebTabs.Info> tabs, List<WebTabs.Visit> recent, String app, int answered, int allowed,
            String screen) {
        public Web(WebPage page, String address, boolean loading, boolean canBack, boolean canForward, int tab,
                List<WebTabs.Info> tabs, List<WebTabs.Visit> recent, String app) {
            this(page, address, loading, canBack, canForward, tab, tabs, recent, app, 0, -1, "");
        }
    }

    public Web web(ServerPlayer player, UUID id) {
        return web(player, id, new PhoneFill.Read());
    }

    /**
     * The same, for the person's screen: what is drawn there is read. Texts of a listed conversation become read and
     * listed recent calls clear the missed-call badge; only an app with the permission lists either.
     */
    public Web shownWeb(ServerPlayer player, UUID id) {
        var read = new PhoneFill.Read();
        var out = web(player, id, read);
        var data = require(player, id).data;
        boolean changed = false;
        for (var peer : read.peers()) changed |= data.markRead(peer);
        if (read.recents() && data.missed() > 0) {
            data.seenMissed();
            changed = true;
        }
        if (changed) touched(id);
        return out;
    }

    private Web web(ServerPlayer player, UUID id, PhoneFill.Read read) {
        var phone = require(player, id);
        var tabs = phone.tabs;
        var browser = tabs.active();
        var app = "";
        var host = browser.appShown();
        var installed = host.isEmpty() ? null : WebApps.get(network.server()).installed(id, host);
        if (installed != null && !installed.newOwner()) app = installed.name();
        var page = browser.shown();
        var mine = appPage(phone);
        int allowed = mine == null ? -1 : mine.allowed();
        if (page != null && page.tools() != null) {
            var apps = WebApps.get(network.server());
            var of = mine == null ? "" : mine.id();
            page = PhoneFill.fill(page, browser.screen(), allowed, () -> new AppRows(phone.data, apps, of), read);
        }
        return new Web(page, browser.address(), browser.loading(),
                app.isEmpty() ? browser.canBack() : browser.appBack(), browser.canForward(),
                tabs.activeId(), tabs.list(), tabs.recent(), app,
                browser.answered(), allowed, browser.screen());
    }

    /** The home screen's Web icon: an app left open in the tab is shown with the browser's bar again. */
    public void leaveApp(ServerPlayer player, UUID id) {
        require(player, id).tabs.active().app("");
        touched(id);
    }

    /** The browser is on screen: a load cut short while it was not is made now. */
    public void showWeb(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        phone.tabs.active().wake(host(phone), network.server().getTickCount());
    }

    public void startPage(ServerPlayer player, UUID id) {
        require(player, id).tabs.active().showStart();
        touched(id);
    }

    /** False at the limit of tabs. */
    public boolean newTab(ServerPlayer player, UUID id) {
        boolean opened = require(player, id).tabs.open();
        touched(id);
        return opened;
    }

    public void selectTab(ServerPlayer player, UUID id, int tab) {
        var phone = require(player, id);
        phone.tabs.select(tab, host(phone), network.server().getTickCount());
        touched(id);
    }

    public void closeTab(ServerPlayer player, UUID id, int tab) {
        var phone = require(player, id);
        phone.tabs.close(tab, host(phone), network.server().getTickCount());
        touched(id);
    }

    public void clearVisited(ServerPlayer player, UUID id) {
        require(player, id).tabs.clearRecent();
        touched(id);
    }

    // ---- "Set up this phone" ----

    public PhoneSetup.State setup(ServerPlayer player, UUID id) {
        return require(player, id).setup.state();
    }

    /**
     * The holder tapped a {@code trunkline:join} link on {@code page}: false if that page is not the one on screen
     * any more.
     */
    public boolean setupLook(ServerPlayer player, UUID id, String page, String code) {
        var phone = require(player, id);
        var target = phone.tabs.joinTarget(code);
        if (target == null || !target.equals(page)) return false;
        phone.setup.look(host(phone), target, code, network.server().getTickCount());
        touched(id);
        return true;
    }

    /** The holder's confirmation of what was listed. */
    public void setupTake(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        if (!phone.setup.page().equals(phone.tabs.joinTarget(phone.setup.code()))) {
            throw new NetException("page_changed", "that page is gone");
        }
        phone.setup.take(host(phone), network.server().getTickCount());
        touched(id);
    }

    public void setupDismiss(ServerPlayer player, UUID id) {
        require(player, id).setup.close();
    }

    /** The answer the sign-in page on screen was waiting for has arrived: its refresh is made now. */
    public void hurryPage(ServerPlayer player, UUID id) {
        require(player, id).tabs.active().hurry();
    }

    private void setUp(Live phone) {
        var setup = phone.setup;
        var grant = setup.tick(now);
        if (grant != null) {
            apply(phone, grant);
            touched(phone.data.id);
        }
    }

    /** Adds what the site granted, each part by the same way as if it had been typed. */
    private void apply(Live phone, PhoneSetup.Grant grant) {
        var id = phone.data.id;
        if (!grant.number().isEmpty()) {
            try {
                var config = new PhoneConfig(grant.number(), grant.domain(), grant.domain(), grant.numberAccount(),
                        grant.numberPassword().getBytes(StandardCharsets.UTF_8));
                keepNumber(phone, config);
                phone.signup = null;
                phone.setup.numberResult(null);
            } catch (NetException e) {
                phone.setup.numberResult(e.code);
            }
        }
    }

    public void navigate(ServerPlayer player, UUID id, String url) {
        var phone = require(player, id);
        phone.tabs.active().navigate(host(phone), url, network.server().getTickCount());
        touched(id);
    }

    public void back(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        phone.tabs.active().back(host(phone), network.server().getTickCount());
        touched(id);
    }

    public void forward(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        phone.tabs.active().forward(host(phone), network.server().getTickCount());
        touched(id);
    }

    public void reload(ServerPlayer player, UUID id) {
        var phone = require(player, id);
        phone.tabs.active().reload(host(phone), network.server().getTickCount());
        touched(id);
    }

    /** See {@link WebBrowser#submit}. */
    public boolean submit(ServerPlayer player, UUID id, int form, Map<Integer, String> values, int submitter) {
        var phone = require(player, id);
        boolean sent = phone.tabs.active().submit(host(phone), form, values, submitter, network.server().getTickCount());
        if (sent) touched(id);
        return sent;
    }

    /**
     * Reads what a location, signal or held item field of the page on screen asks for and writes it into the page,
     * where only this phone's holder sees it until they agree to send the form. False if there is no such field.
     */
    public boolean sense(ServerPlayer player, UUID id, int form, int field) {
        var phone = require(player, id);
        var tab = phone.tabs.active();
        var page = tab.page();
        if (page == null || form < 0 || form >= page.forms().size()) return false;
        var fields = page.forms().get(form).fields();
        if (field < 0 || field >= fields.size()) return false;
        var type = fields.get(field).type();
        String value;
        if (type.equals(Senses.LOCATION)) {
            var at = player.blockPosition();
            value = Senses.location(at.getX(), at.getY(), at.getZ(),
                    player.level().dimension().location().toString());
        } else if (type.equals(Senses.SIGNAL)) {
            var wifi = joined(phone);
            value = wifi == null ? Senses.signal("", "", 0)
                    : Senses.signal(wifi.ssid(), wifi.kind(), wifi.signal());
        } else if (type.equals(Senses.ITEM)) {
            var stack = player.getMainHandItem();
            value = stack.isEmpty() ? Senses.item("", 0)
                    : Senses.item(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount());
        } else {
            return false;
        }
        if (!tab.offer(form, field, value)) return false;
        touched(id);
        return true;
    }

    public void clearCookies(ServerPlayer player, UUID id) {
        require(player, id).data.cookies.clear();
    }
}
