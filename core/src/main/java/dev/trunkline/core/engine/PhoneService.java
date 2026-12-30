package dev.trunkline.core.engine;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.ServicePort;
import dev.trunkline.core.host.InterfaceInfo;
import dev.trunkline.core.phone.ActiveCall;
import dev.trunkline.core.phone.AnswerMode;
import dev.trunkline.core.phone.CallInfo;
import dev.trunkline.core.phone.CallOffer;
import dev.trunkline.core.phone.ConferenceLink;
import dev.trunkline.core.phone.FaxListener;
import dev.trunkline.core.phone.Forward;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneEndpoint;
import dev.trunkline.core.phone.PhoneMessage;
import dev.trunkline.core.phone.PhoneReply;
import dev.trunkline.core.phone.SignupRequest;
import dev.trunkline.core.phone.PhoneNames;
import dev.trunkline.core.phone.PhoneObserver;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.core.phone.PhoneStatus;
import dev.trunkline.core.phone.PhoneTransport;
import dev.trunkline.core.phone.CallFilter;
import dev.trunkline.core.phone.Phones;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/** Runs a {@link PhoneEndpoint} on each phone's host stack. All state is guarded by the engine lock. */
final class PhoneService implements Phones {
    private final class Device implements PhoneTransport {
        final HostStack host;
        final PhoneEndpoint endpoint;
        int port;
        final int dnsPort;
        Consumer<PhoneMessage> inbox;
        CallFilter filter;
        volatile FaxListener fax;
        final Map<String, Consumer<PhoneReply>> outcomes = new LinkedHashMap<>();

        Device(HostStack host) {
            this.host = host;
            // 5060 unless a program (an exchange on this computer) has it, or comes to ask for it.
            port = host.openService(5060, new ServicePort() {
                @Override
                public void receive(Ip4 from, int fromPort, byte[] data) {
                    deliver(from, fromPort, data);
                }

                @Override
                public void refused(Ip4 to, int toPort, DropReason reason) {
                    // Only what will not get better by asking again ends a call.
                    if (reason == DropReason.RESTRICTED) {
                        endpoint.refused(to, toPort, reason.code);
                    }
                }
            }, this::moved);
            dnsPort = host.openService(0, (from, fromPort, data) -> deliverDns(from, fromPort, data));
            endpoint = new PhoneEndpoint(this);
        }

        private void moved(int next) {
            port = next;
            endpoint.portChanged();
        }

        private void deliver(Ip4 from, int fromPort, byte[] data) {
            endpoint.receive(from, fromPort, data);
        }

        private void deliverDns(Ip4 from, int fromPort, byte[] data) {
            endpoint.receiveDns(from, fromPort, data);
        }

        @Override
        public long now() {
            return engine.env().now();
        }

        @Override
        public Random random() {
            return engine.env().random();
        }

        @Override
        public String send(Ip4 to, int toPort, byte[] data) {
            var drop = host.sendService(port, to, toPort, data);
            return drop == null || drop == DropReason.LOSS ? null : drop.code;
        }

        @Override
        public void sendDns(Ip4 server, byte[] data) {
            host.sendService(dnsPort, server, 53, data);
        }

        private InterfaceInfo configured() {
            for (var info : engine.env().interfaces(host)) {
                if (info.up() && info.address() != null) return info;
            }
            return null;
        }

        /** Signature checks run beside the server, and their result comes back under the lock. */
        @Override
        public void offLock(Supplier<Boolean> work, Consumer<Boolean> done) {
            WORKERS.execute(() -> {
                boolean result;
                try {
                    result = work.get();
                } catch (RuntimeException e) {
                    result = false;
                }
                boolean verdict = result;
                run(() -> {
                    if (devices.get(host.id) == this) done.accept(verdict);
                });
            });
        }

        @Override
        public Ip4 localAddress() {
            var info = configured();
            return info == null ? null : info.address().address();
        }

        @Override
        public List<Ip4> dnsServers() {
            var info = configured();
            return info == null ? List.of() : info.dns();
        }

        private void tell(Consumer<PhoneObserver> event) {
            for (var observer : observers) engine.later(() -> event.accept(observer));
        }

        @Override
        public void callsChanged(List<CallInfo> calls) {
            var block = engine.blockOf(host.id);
            tell(o -> o.callsChanged(host.id, block, calls));
        }

        @Override
        public void queued(String callId, CallInfo.Queued queued) {
            var block = engine.blockOf(host.id);
            tell(o -> o.queued(host.id, block, callId, queued));
        }

        @Override
        public void menu(String callId, CallInfo.Menu menu) {
            var block = engine.blockOf(host.id);
            tell(o -> o.menu(host.id, block, callId, menu));
        }

        @Override
        public void offer(CallOffer offer) {
            var block = engine.blockOf(host.id);
            tell(o -> o.offer(host.id, block, offer));
        }

        @Override
        public void members(String callId, List<CallInfo.Member> members, String announce) {
            var block = engine.blockOf(host.id);
            tell(o -> o.members(host.id, block, callId, members, announce));
        }

        @Override
        public void fax(Ip4 from, int fromPort, byte[] data) {
            var listener = fax;
            if (listener != null) engine.later(() -> listener.receive(from, fromPort, data));
        }

        @Override
        public boolean acceptsMessages() {
            return inbox != null;
        }

        @Override
        public boolean accepts(CallFilter.Kind kind, String from, boolean verified) {
            return filter == null || filter.accepts(kind, from, verified);
        }

        @Override
        public void message(PhoneMessage message) {
            var target = inbox;
            engine.later(() -> target.accept(message));
        }

        @Override
        public void reply(PhoneReply reply) {
            var outcome = outcomes.remove(reply.id());
            if (outcome != null) engine.later(() -> outcome.accept(reply));
        }

        @Override
        public boolean allowHash(int iterations) {
            return engine.consumeHashBudget(host.id, iterations);
        }

        @Override
        public void changed(PhoneStatus status) {
            var block = engine.blockOf(host.id);
            if (host.id >= 0) {
                if (status.callId() == null) engine.env().emit(host, "trunkline_phone", status.state().code());
                else if (status.reason() == null) {
                    engine.env().emit(host, "trunkline_phone", status.state().code(), status.callId());
                } else {
                    engine.env().emit(host, "trunkline_phone", status.state().code(), status.callId(), status.reason());
                }
            }
            for (var observer : observers) engine.later(() -> observer.changed(host.id, block, status));
        }
    }

    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(2, task -> {
        var thread = new Thread(task, "trunkline-caller-id");
        thread.setDaemon(true);
        return thread;
    });

    private final NetEngine engine;
    private final Map<Integer, Device> devices = new LinkedHashMap<>();
    private final List<PhoneObserver> observers = new CopyOnWriteArrayList<>();
    private volatile IntFunction<String> voice = hostId -> "no_voice_mod";

    PhoneService(NetEngine engine) {
        this.engine = engine;
    }

    private <T> T locked(Supplier<T> action) {
        return engine.locked(action);
    }

    private void run(Runnable action) {
        engine.locked(() -> {
            action.run();
            return null;
        });
    }

    /** Lock held: the block is gone, or the computer is stopping. */
    void remove(int hostId) {
        var device = devices.get(hostId);
        if (device == null) return;
        device.endpoint.shutdown();
        device.host.closeService(device.port);
        device.host.closeService(device.dnsPort);
        devices.remove(hostId);
    }

    void tick() {
        for (var device : new ArrayList<>(devices.values())) {
            if (device.host.running()) device.endpoint.tick();
        }
        load();
    }

    /** A link which refuses a call for this long marks it, and this long without a refusal clears the mark. */
    private static final int CONGESTED_TICKS = 40;
    private static final int CLEAR_TICKS = 20;

    /** How a call fares on the links: ticks in a row refused, or carried. */
    private static final class Load {
        int refused;
        int carried;
        boolean congested;
    }

    private final Map<String, Load> loads = new LinkedHashMap<>();

    /** Takes what every connected leg needs this tick on the links it crosses, both ways. */
    private void load() {
        if (!engine.limits().sharedCapacity) return;
        var seen = new HashSet<String>();
        int bytes = Math.max(1, engine.limits().callBytes / 20);
        for (var pair : pairs()) {
            // One leg, one demand: a conference has a leg for each member.
            if (!pair.open() || !seen.add(pair.legA().callId())) continue;
            var flow = "call:" + pair.legA().callId();
            boolean there = engine.carry(pair.a().host, pair.legA().peerAddress(), pair.legA().peerPort(),
                    pair.b().host, flow, bytes);
            boolean back = engine.carry(pair.b().host, pair.legB().peerAddress(), pair.legB().peerPort(),
                    pair.a().host, flow, bytes);
            var load = loads.computeIfAbsent(pair.legA().callId(), k -> new Load());
            if (there && back) {
                load.refused = 0;
                if (load.congested && ++load.carried >= CLEAR_TICKS) load.congested = false;
            } else {
                load.carried = 0;
                if (++load.refused >= CONGESTED_TICKS) load.congested = true;
            }
            pair.a().endpoint.congested(pair.legA().callId(), load.congested);
            pair.b().endpoint.congested(pair.legB().callId(), load.congested);
        }
        // A held or ended leg demands nothing and carries no mark.
        for (var entry : List.copyOf(loads.entrySet())) {
            if (seen.contains(entry.getKey())) continue;
            if (entry.getValue().congested) {
                for (var device : devices.values()) device.endpoint.congested(entry.getKey(), false);
            }
            loads.remove(entry.getKey());
        }
    }

    Map<NodePos, PhoneConfig> blockConfigs() {
        var out = new TreeMap<NodePos, PhoneConfig>();
        for (var device : devices.values()) {
            var pos = device.host.id < 0 ? engine.blockOf(device.host.id) : null;
            if (pos != null && device.endpoint.config() != null) out.put(pos, device.endpoint.config());
        }
        return out;
    }

    /** The phone of a host, created for a computer on first use. */
    private Device device(int hostId) {
        var device = devices.get(hostId);
        if (device != null) return device;
        var host = hostId >= 0 ? engine.host(hostId) : null;
        if (host == null) throw new NetException("not_found", "no such phone");
        if (!host.running()) throw new NetException("host_down", "the computer is off");
        device = new Device(host);
        devices.put(hostId, device);
        return device;
    }

    @Override
    public int hostId(NodePos pos) {
        return locked(() -> {
            var spec = engine.node(pos);
            if (spec == null || spec.kind() != NodeKind.PHONE) throw new NetException("not_found", "no phone there");
            // The telephone starts on first use.
            var host = engine.builtinHost(pos);
            devices.computeIfAbsent(host.id, id -> new Device(host));
            return host.id;
        });
    }

    @Override
    public void configure(int hostId, PhoneConfig config) {
        run(() -> {
            if (config == null && !devices.containsKey(hostId) && hostId >= 0) return;
            device(hostId).endpoint.configure(config);
        });
    }

    @Override
    public PhoneConfig config(int hostId) {
        return locked(() -> {
            var device = devices.get(hostId);
            return device == null ? null : device.endpoint.config();
        });
    }

    @Override
    public String pass(int hostId) {
        return on(hostId, "", PhoneEndpoint::pass);
    }

    @Override
    public void sim(int hostId, String simId) {
        run(() -> {
            if ((simId == null || simId.isEmpty()) && !devices.containsKey(hostId)) return;
            device(hostId).endpoint.setSim(simId);
        });
    }

    @Override
    public PhoneStatus status(int hostId) {
        return locked(() -> {
            var device = devices.get(hostId);
            return device != null ? device.endpoint.status()
                    : new PhoneStatus(PhoneState.IDLE, null, null, null, null, false, false, false, false, null);
        });
    }

    @Override
    public String dial(int hostId, String target, boolean byHuman) {
        return locked(() -> {
            var device = device(hostId);
            return device.endpoint.dial(onThisNetwork(device, target), byHuman);
        });
    }

    @Override
    public String nearbyTarget(int hostId, String target) {
        return locked(() -> onThisNetwork(device(hostId), target));
    }

    /**
     * Without an exchange a bare number means a phone nearby: on the same network, or on another port of the
     * same router. Anything else is returned unchanged.
     */
    private String onThisNetwork(Device caller, String target) {
        var config = caller.endpoint.config();
        var identity = PhoneNames.parse(target);
        if (identity == null || identity.address() != null || identity.domain() != null
                || config != null && config.hasExchange()) {
            return target;
        }
        String found = null;
        for (var other : devices.values()) {
            var theirs = other.endpoint.config();
            var address = other == caller ? null : other.localAddress();
            if (theirs == null || address == null || !other.host.running() || !theirs.number().equals(identity.number())
                    || !engine.nearby(caller.host, other.host)) {
                continue;
            }
            if (found != null) throw new NetException("invalid", "several phones here have that number: dial ip:address");
            found = "ip:" + address + ":" + other.port;
        }
        return found != null ? found : target;
    }

    @Override
    public void screen(int hostId, CallFilter filter) {
        run(() -> {
            if (filter != null || devices.containsKey(hostId)) device(hostId).filter = filter;
        });
    }

    @Override
    public void receiveMessages(int hostId, Consumer<PhoneMessage> inbox) {
        Objects.requireNonNull(inbox);
        run(() -> device(hostId).inbox = inbox);
    }

    @Override
    public void sendMessage(int hostId, String id, String target, String text, long sentAt,
            Consumer<PhoneReply> outcome) {
        run(() -> {
            var device = device(hostId);
            var to = onThisNetwork(device, target);
            var previous = device.outcomes.putIfAbsent(id, outcome);
            if (previous != null) throw new NetException("in_use", "that is still being sent");
            try {
                device.endpoint.sendMessage(id, to, text, sentAt);
            } catch (NetException e) {
                device.outcomes.remove(id);
                throw e;
            }
        });
    }

    @Override
    public String signUp(int hostId, String exchange, SignupRequest request, Consumer<PhoneReply> outcome) {
        return locked(() -> {
            var device = device(hostId);
            var random = engine.env().random();
            var id = new java.util.UUID(random.nextLong(), random.nextLong()).toString();
            device.outcomes.put(id, outcome);
            try {
                device.endpoint.signUp(id, exchange, request);
            } catch (NetException e) {
                device.outcomes.remove(id);
                throw e;
            }
            return id;
        });
    }

    @Override
    public boolean answer(int hostId, String callId) {
        return locked(() -> devices.containsKey(hostId) && devices.get(hostId).endpoint.answer(callId));
    }

    @Override
    public boolean decline(int hostId, String callId) {
        return locked(() -> devices.containsKey(hostId) && devices.get(hostId).endpoint.decline(callId));
    }

    @Override
    public boolean confirm(int hostId, String callId) {
        return locked(() -> devices.containsKey(hostId) && devices.get(hostId).endpoint.confirm(callId));
    }

    @Override
    public void revokeConsent(int hostId, String callId) {
        run(() -> {
            var device = devices.get(hostId);
            if (device != null) device.endpoint.revokeConsent(callId);
        });
    }

    @Override
    public void hangup(int hostId) {
        run(() -> {
            var device = devices.get(hostId);
            if (device != null) device.endpoint.hangup();
        });
    }

    @Override
    public void mute(int hostId, boolean muted) {
        run(() -> device(hostId).endpoint.mute(muted));
    }

    @Override
    public void programMute(int hostId, boolean muted) {
        run(() -> device(hostId).endpoint.programMute(muted));
    }

    private boolean owns(HostStack host, Ip4 address) {
        return engine.env().interfaces(host).stream()
                .anyMatch(i -> i.up() && i.address() != null && i.address().address().equals(address));
    }

    /** Whether this address and port are that telephone: its own, or how others see it through a home router. */
    private boolean names(Ip4 address, int port, Device device) {
        if (port == device.port && owns(device.host, address)) return true;
        var seen = engine.outside(device.host.id, Proto.DATAGRAM, device.port);
        return seen != null && seen.port() == port && seen.address().equals(address);
    }

    @Override
    public boolean reaches(int from, int to, String callId) {
        return locked(() -> {
            var near = devices.get(from);
            var far = devices.get(to);
            if (near == null || far == null) return false;
            for (var leg : near.endpoint.legs()) {
                if (leg.callId().equals(callId) && names(leg.peerAddress(), leg.peerPort(), far)) {
                    return engine.reaches(near.host, leg.peerAddress(), leg.peerPort(), far.host);
                }
            }
            return false;
        });
    }

    /** A call whose two ends are on this server and name each other. */
    private record Pair(Device a, PhoneEndpoint.Leg legA, Device b, PhoneEndpoint.Leg legB) {
        ActiveCall call(PhoneService service) {
            return new ActiveCall(legA.callId(), service.party(a, legA), service.party(b, legB));
        }

        /** Nothing on hold and nobody still being announced. */
        boolean open() {
            return !legA.held() && !legB.held() && legA.ready() && legB.ready();
        }
    }

    /** Lock held. */
    private List<Pair> pairs() {
        var out = new ArrayList<Pair>();
        var list = new ArrayList<>(devices.values());
        var legs = list.stream().map(d -> d.endpoint.legs()).toList();
        for (int i = 0; i < list.size(); i++) {
            var a = list.get(i);
            for (var legA : legs.get(i)) {
                search:
                for (int j = i + 1; j < list.size(); j++) {
                    var b = list.get(j);
                    for (var legB : legs.get(j)) {
                        // Both must name each other: same call id, and each the other's address and port.
                        if (!Objects.equals(legA.callId(), legB.callId())
                                || !names(legA.peerAddress(), legA.peerPort(), b)
                                || !names(legB.peerAddress(), legB.peerPort(), a)) {
                            continue;
                        }
                        out.add(new Pair(a, legA, b, legB));
                        break search;
                    }
                }
            }
        }
        return out;
    }

    @Override
    public List<ActiveCall> activeCalls() {
        return locked(() -> pairs().stream().filter(Pair::open).map(p -> p.call(this)).toList());
    }

    @Override
    public List<ConferenceLink> conferenceLinks() {
        return locked(() -> {
            var members = new LinkedHashMap<Integer, List<ActiveCall>>();
            for (var pair : pairs()) {
                // The host's side of a member's call says so; a member never does.
                if (!pair.open() || !pair.legA().consented() || !pair.legB().consented()
                        || pair.legA().member() == pair.legB().member()) {
                    continue;
                }
                var host = pair.legA().member() ? pair.a() : pair.b();
                members.computeIfAbsent(host.host.id, id -> new ArrayList<>()).add(pair.call(this));
            }
            var out = new ArrayList<ConferenceLink>();
            members.forEach((host, list) -> {
                for (int i = 0; i < list.size(); i++) {
                    for (int j = i + 1; j < list.size(); j++) {
                        out.add(new ConferenceLink(host, list.get(i), list.get(j)));
                    }
                }
            });
            return out;
        });
    }

    private ActiveCall.Party party(Device device, PhoneEndpoint.Leg leg) {
        return new ActiveCall.Party(device.host.id, engine.blockOf(device.host.id), leg.consented(), leg.muted());
    }

    /** An action on a phone which may not exist. */
    private <T> T on(int hostId, T otherwise, java.util.function.Function<PhoneEndpoint, T> action) {
        return locked(() -> {
            var device = devices.get(hostId);
            return device == null ? otherwise : action.apply(device.endpoint);
        });
    }

    @Override
    public List<CallInfo> calls(int hostId) {
        return on(hostId, List.of(), PhoneEndpoint::calls);
    }

    @Override
    public List<CallOffer> offers(int hostId) {
        return on(hostId, List.of(), PhoneEndpoint::offers);
    }

    @Override
    public boolean hold(int hostId, String callId) {
        return on(hostId, false, e -> e.hold(callId));
    }

    @Override
    public boolean resume(int hostId, String callId) {
        return on(hostId, false, e -> e.resume(callId));
    }

    @Override
    public boolean swap(int hostId) {
        return on(hostId, false, PhoneEndpoint::swap);
    }

    @Override
    public boolean answer(int hostId, String callId, AnswerMode mode) {
        return on(hostId, false, e -> e.answer(callId, mode));
    }

    @Override
    public boolean hangup(int hostId, String callId) {
        return on(hostId, false, e -> e.hangup(callId));
    }

    @Override
    public void hangupAll(int hostId) {
        on(hostId, false, e -> {
            e.hangupAll();
            return true;
        });
    }

    @Override
    public void revokeAllConsent(int hostId) {
        on(hostId, false, e -> {
            e.revokeAllConsent();
            return true;
        });
    }

    @Override
    public boolean transfer(int hostId, String callId, String target) {
        return locked(() -> {
            var device = devices.get(hostId);
            return device != null && device.endpoint.transfer(callId, onThisNetwork(device, target));
        });
    }

    @Override
    public boolean transferTo(int hostId, String callId, String otherCallId) {
        return on(hostId, false, e -> e.transferTo(callId, otherCallId));
    }

    @Override
    public String connect(int hostId, String offerId) {
        return on(hostId, null, e -> e.connect(offerId));
    }

    @Override
    public boolean refuseOffer(int hostId, String offerId) {
        return on(hostId, false, e -> e.refuseOffer(offerId));
    }

    @Override
    public boolean conference(int hostId) {
        return on(hostId, false, PhoneEndpoint::conference);
    }

    @Override
    public String invite(int hostId, String target) {
        return locked(() -> {
            var device = device(hostId);
            return device.endpoint.invite(onThisNetwork(device, target));
        });
    }

    @Override
    public boolean removeMember(int hostId, String callId) {
        return on(hostId, false, e -> e.removeMember(callId));
    }

    @Override
    public boolean digit(int hostId, String callId, String digit) {
        return on(hostId, false, e -> e.digit(callId, digit));
    }

    @Override
    public void setForward(int hostId, Forward forward) {
        run(() -> device(hostId).endpoint.setForward(forward));
    }

    @Override
    public Forward confirmedForward(int hostId) {
        return on(hostId, null, PhoneEndpoint::confirmedForward);
    }

    @Override
    public void faxListener(int hostId, FaxListener listener) {
        run(() -> {
            if (listener != null || devices.containsKey(hostId)) device(hostId).fax = listener;
        });
    }

    @Override
    public String sendFax(int hostId, Ip4 to, int port, byte[] data) {
        return locked(() -> device(hostId).endpoint.sendFax(to, port, data));
    }

    @Override
    public void observe(PhoneObserver observer) {
        observers.add(Objects.requireNonNull(observer));
    }

    @Override
    public void voiceStatus(IntFunction<String> provider) {
        voice = Objects.requireNonNull(provider);
    }

    @Override
    public String voiceStatusOf(int hostId) {
        return voice.apply(hostId);
    }
}
