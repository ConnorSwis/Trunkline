package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.secure.Signed;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * The signalling state machine of one telephone (docs/protocols/basics.md, and
 * docs/protocols/phone.md): exchange registration with challenge login, calls, redirects and hunt lists, retransmission, ring
 * timeout, keepalive, simultaneous calls, hold, call waiting, transfer and conferences. A phone holds several
 * calls, each with its own id, peer address, sequence numbers, verification and consent. It counts how long each
 * call was connected and reports that to its exchange, where the exchange asked for call records. Apart from handover
 * tickets it is deterministic: time, randomness and the network come from a {@link PhoneTransport}. It carries
 * no audio; it only records which side a human has consented on, and what is held.
 *
 * <p>Not thread safe: the owner serialises calls (the engine uses its lock).
 */
public final class PhoneEndpoint {
    /** Retransmission: 500 ms doubling up to 4 s, giving up after 16 s. */
    static final int RETRY_FIRST = 10;
    static final int RETRY_MAX = 80;
    static final int RETRY_TOTAL = 320;
    static final int RING_TICKS = 900;
    static final int KEEPALIVE_TICKS = 100;
    static final int SILENCE_TICKS = 300;
    private static final int SHOW_ENDED_TICKS = 100;
    private static final int REGISTER_DEFAULT_SECONDS = 120;
    private static final int REGISTER_RETRY_TICKS = 600;
    private static final int MAX_REDIRECTS = 4;
    private static final int MAX_HUNT = 32;
    private static final int TABLE = 64;
    private static final int TRANSACTION_MEMORY = 640;
    /** An exchange may not ask a phone to spend more than this on one login. */
    static final int MAX_ITERATIONS = 50_000;
    private static final int RINGS_PER_MINUTE = 6;
    private static final int REPLY_BURST = 20;
    public static final int MAX_MESSAGE_BYTES = 500;
    private static final int MESSAGES_PER_MINUTE = 60;
    /** How long a received message id is remembered, and how many. */
    private static final int MESSAGE_MEMORY = 12_000;
    private static final int MESSAGE_TABLE = 256;
    /** Own calls: one in front and one held or waiting. */
    private static final int MAX_CALLS = 2;
    static final int MAX_MEMBERS = 7;
    /** A newcomer is announced this long before any audio flows to or from them. */
    static final int ANNOUNCE_TICKS = 20;
    static final int OFFER_TICKS = 600;
    static final int TICKET_TICKS = 1200;
    static final int MENU_TICKS = 1200;
    static final int QUEUE_TICKS = 18_000;
    private static final int TRANSFER_WAIT_TICKS = OFFER_TICKS + 200;
    private static final int OFFERS_PER_MINUTE = 6;
    /** How often a running call is reported to the exchange which keeps records. */
    static final int RECORD_TICKS = 1200;
    private static final int MAX_SIM = 64;
    private static final int MAX_NAME = 128;
    private static final int MAX_ANNOUNCE = 160;
    private static final int MAX_EXCHANGE_TEXT = 200;
    private static final int MAX_LABEL = 40;
    private static final SecureRandom TICKETS = new SecureRandom();

    /** A request or response repeated until it is answered or its time is up. */
    private static final class Repeat {
        final String call;
        final long seq;
        final Ip4 address;
        final int port;
        final byte[] data;
        long nextAt;
        int interval = RETRY_FIRST;
        final long deadline;
        /** Told the answer, or null when there was none in time. */
        Consumer<PhoneWire.Message> done;

        Repeat(String call, long seq, Ip4 address, int port, byte[] data, long now) {
            this.call = call;
            this.seq = seq;
            this.address = address;
            this.port = port;
            this.data = data;
            this.nextAt = now + RETRY_FIRST;
            this.deadline = now + RETRY_TOTAL;
        }

        boolean from(Ip4 other, int otherPort) {
            return address.equals(other) && port == otherPort;
        }
    }

    private record Key(Ip4 address, int port, String call, long seq) {
    }

    private record Remembered(byte[] reply, long expires) {
    }

    /** Where a call goes next: an identity to resolve, and the identity named in {@code to}. */
    private record Target(PhoneNames.Identity identity, String to, int ringTicks) {
    }

    /** A redirecting exchange: only such a one may later move a ringing call to a member who picks it up. */
    private record Introducer(Ip4 address, int port, String domain, String to) {
    }

    /** A {@code REFER} waiting for the person. */
    private record Refer(String id, PhoneNames.Identity to, String display, String ticket, long expires) {
    }

    /** A ticket announced by the peer of a call: its holder will ask to take over. */
    private record Expect(String ticket, String from, long expires) {
    }

    private static final class Call {
        boolean congested;
        final String id;
        final boolean outgoing;
        PhoneState state;
        String peer;
        Ip4 address;
        int port;
        boolean consent;
        /** The caller's identity was proved by its exchange (callee only). */
        boolean verified;
        /** Caller: what our exchange signed for the next INVITE, and whether we have asked it yet. */
        String proof;
        boolean askedOwn;
        boolean viaOwn;
        boolean askingOwn;

        // Caller: the hunt list and the current attempt.
        final ArrayDeque<Target> targets = new ArrayDeque<>();
        final Set<String> tried = new HashSet<>();
        int redirects;
        Target target;
        PhoneResolver.Lookup lookup;
        Repeat invite;
        boolean provisional;
        long ringDeadline;
        long attemptSeq;
        String lastFailure = "no_answer";

        // Callee.
        long inviteSeq;
        Repeat accept;

        // Both, once answered.
        long lastHeard;
        long nextKeepalive;
        String sendError;
        long seq;

        // Hold. "autoHeld": held only because this person took a transfer, undone if that fails.
        boolean held;
        boolean autoHeld;
        boolean heldByPeer;
        /** The last UPDATE of each kind applied, so that late copies change nothing. */
        long heldSeq = -1;
        long membersSeq = -1;
        long expectSeq = -1;
        long referSeq = -1;

        // Host of a conference.
        boolean member;
        /** Dialled to join the conference once answered. */
        boolean inviting;
        int added;
        int acked;
        int sent;
        boolean updating;
        long readyAt = -1;

        // What is told to this side about the conference (either role).
        List<CallInfo.Member> members = List.of();
        String announce;

        // Before an answer.
        CallInfo.Queued queued;
        long queuedSince = -1;
        CallInfo.Menu menu;
        CallInfo.Menu answeredMenu;
        long menuSince;
        final List<Introducer> introducers = new ArrayList<>();
        boolean pickedUp;

        // Transfer: asked for by us, asked of us, and the call replacing another.
        String transfer;
        String transferOffer;
        long transferDeadline;
        Refer refer;
        Expect expect;
        /** Sent with INVITEs to a phone: it shows who is being handed over. */
        String ticket;
        String referredFrom;
        String referredOffer;
        /** Callee: the call whose peer handed this caller to us. */
        String handoverOf;
        String handoverOffer;

        // The call record: how long this leg was connected, hold apart, and who is told.
        long talkTicks;
        long heldTicks;
        /** The tick up to which time has been counted, or -1 while not connected. */
        long counted = -1;
        boolean countedHeld;
        boolean conferenced;
        boolean recorded;
        /** An incoming call which was dialled to our address, past any exchange. */
        boolean direct;
        Ip4 recordAddress;
        int recordPort;
        String recordFrom;
        long nextRecord;
        /** Seconds an exchange allows this call once connected, or 0 for no limit, and the tick it ends at. */
        int maxSeconds;
        long endsAt = Long.MAX_VALUE;
        /** The call this one took over from. */
        String previous;
        /** Why the record says it ended, where that differs from what the phone shows. */
        String endedAs;

        Call(String id, boolean outgoing) {
            this.id = id;
            this.outgoing = outgoing;
        }
    }

    private enum Registration {
        OFF, RESOLVING, SENT, ANSWERING, DONE, WAITING
    }

    private final PhoneTransport transport;
    private final PhoneResolver resolver;
    private PhoneConfig config;
    private final List<Call> calls = new ArrayList<>();
    /** Counts changes of the conference this phone hosts. */
    private int membership;
    private Forward forward;
    private boolean forwardAsked;
    private Forward confirmedForward;
    /** Set by a person, and by a program: only a person can take back the first. */
    private boolean humanMuted;
    private boolean programMuted;

    // What is shown after a call.
    private PhoneState endedState;
    private String endedCall;
    private String endedPeer;
    private Ip4 endedAddress;
    private String endedDirection;
    private String endedReason;
    private long endedUntil;

    private final List<Repeat> requests = new ArrayList<>(); // BYE and CANCEL awaiting OK
    private final List<Repeat> finals = new ArrayList<>(); // final refusals awaiting ACK
    private final LinkedHashMap<Key, Remembered> answered = new LinkedHashMap<>();
    private final LinkedHashMap<Key, Long> cancelled = new LinkedHashMap<>();
    /** Attempts given up on; a late OK from one of them is hung up. */
    private final LinkedHashMap<Key, Long> abandoned = new LinkedHashMap<>();
    private final LinkedHashMap<Ip4, ArrayDeque<Long>> rings = new LinkedHashMap<>();
    private final LinkedHashMap<Ip4, ArrayDeque<Long>> offerRates = new LinkedHashMap<>();
    private double replyTokens = REPLY_BURST;
    private long replyTokensAt;

    private Registration registration = Registration.OFF;
    private boolean registered;
    private String registrationError;
    private String registrationCall;
    private long registrationSeq;
    private Repeat register;
    private PhoneNames.Identity exchange;
    private Ip4 registeredFrom;
    private long registerAt;
    private PhoneResolver.Lookup registrationLookup;
    private byte[] cachedVerifier;
    private String cachedChallenge;
    /** Whether the exchange we registered with keeps call records. */
    private boolean recordsWanted;
    /** The SIM whose number is registered, or "", and the pass the exchange signed for it. */
    private String sim = "";
    private String pass = "";

    private final PhoneRequests outgoing;
    private final CallerCheck callers;
    /** INVITEs and messages whose sender is being checked. */
    private final Set<Key> checkingCalls = new HashSet<>();
    private final Set<String> checkingTexts = new HashSet<>();
    private final LinkedHashMap<Ip4, ArrayDeque<Long>> checkRates = new LinkedHashMap<>();
    private boolean endedVerified;
    private final LinkedHashMap<String, Long> received = new LinkedHashMap<>();
    private final LinkedHashMap<Ip4, ArrayDeque<Long>> messageRates = new LinkedHashMap<>();

    private PhoneStatus published;
    private List<CallInfo> publishedCalls = List.of();
    private List<CallOffer> publishedOffers = List.of();

    public PhoneEndpoint(PhoneTransport transport) {
        this.transport = transport;
        this.resolver = new PhoneResolver(transport);
        this.outgoing = new PhoneRequests(transport, resolver);
        this.callers = new CallerCheck(transport);
        this.published = status();
    }

    // ---- local operations ----

    public PhoneConfig config() {
        return config;
    }

    /** Sets or (null) clears the number and exchange. A call in progress continues. */
    public void configure(PhoneConfig next) {
        config = next;
        pass = "";
        stopRegistration();
        registrationError = null;
        if (next != null && next.hasExchange()) startRegistration();
        publish();
    }

    private Call byId(String callId) {
        for (var c : calls) {
            if (c.id.equals(callId)) return c;
        }
        return null;
    }

    /** The call these datagrams belong to: its id and its own peer address. */
    private Call find(Ip4 from, int port, PhoneWire.Message message) {
        var c = byId(message.call());
        return c != null && from.equals(c.address) && port == c.port ? c : null;
    }

    /** A second caller ringing while another call is up. */
    private boolean waiting(Call c) {
        return c.state == PhoneState.RINGING_IN
                && calls.stream().anyMatch(o -> o != c && o.state != PhoneState.RINGING_IN);
    }

    /** The call {@link #status} describes, or null. */
    private Call front() {
        for (var c : calls) {
            if (!c.held && !waiting(c)) return c;
        }
        for (var c : calls) {
            if (!waiting(c)) return c;
        }
        return calls.isEmpty() ? null : calls.getFirst();
    }

    private boolean hosting() {
        return calls.stream().anyMatch(c -> c.member || c.inviting);
    }

    public PhoneStatus status() {
        var call = front();
        var direction = endedDirection;
        if (call != null) {
            boolean awaiting = call.state == PhoneState.RINGING_IN || !call.consent;
            direction = call.outgoing ? "out" : "in";
            return new PhoneStatus(call.state, call.id, call.peer, call.address, direction, registered, muted(),
                    call.consent, awaiting, null, call.verified);
        }
        if (endedState != null) {
            return new PhoneStatus(endedState, endedCall, endedPeer, endedAddress, direction, registered, muted(), false,
                    false, endedReason, endedVerified);
        }
        return new PhoneStatus(PhoneState.IDLE, null, null, null, null, registered, muted(), false, false,
                registered ? null : registrationError);
    }

    /** Every connection, the one in front first. */
    public List<CallInfo> calls() {
        var out = new ArrayList<CallInfo>();
        var front = front();
        if (front != null) out.add(info(front));
        for (var c : calls) {
            if (c != front) out.add(info(c));
        }
        return List.copyOf(out);
    }

    private CallInfo info(Call c) {
        var members = c.member ? others(c) : c.members;
        return new CallInfo(c.id, c.state, c.peer, c.address, c.outgoing ? "out" : "in", c.verified, c.consent,
                c.state == PhoneState.RINGING_IN || !c.consent, c.held, c.heldByPeer, waiting(c),
                c.member || c.inviting || !c.members.isEmpty(), c.member || c.inviting, members, c.queued, c.menu,
                c.transfer, c.congested);
    }

    public List<CallOffer> offers() {
        var out = new ArrayList<CallOffer>();
        for (var c : calls) {
            var refer = c.refer;
            if (refer != null) {
                out.add(new CallOffer(refer.id, CallOffer.Kind.REFER, c.id, c.peer, refer.to.toString(), refer.display,
                        false, null));
            }
            var old = c.handoverOf == null || c.state != PhoneState.RINGING_IN ? null : byId(c.handoverOf);
            if (old != null) {
                out.add(new CallOffer(c.handoverOffer, CallOffer.Kind.HANDOVER, old.id, old.peer, c.peer, c.peer,
                        c.verified, c.id));
            }
        }
        return List.copyOf(out);
    }

    /**
     * Starts a call. {@code byHuman} records that a person performed a native action for it; a program passes
     * false and the call keeps this side's microphone closed until {@link #confirm}. A second call can be
     * started while the first is on hold.
     */
    public String dial(String text, boolean byHuman) {
        var identity = PhoneNames.parse(text);
        if (identity == null) throw new NetException("invalid", "dial number, number@domain or ip:10.0.1.7");
        if (hosting() || calls.size() >= MAX_CALLS
                || calls.stream().anyMatch(c -> c.state != PhoneState.ACTIVE || !c.held)) {
            throw new NetException("in_use", "a call is in progress; hang up or hold it first");
        }
        requireDialable(identity);
        var next = outgoingCall(identity, byHuman);
        attemptNext(next);
        publish();
        return next.id;
    }

    private void requireDialable(PhoneNames.Identity identity) {
        if (transport.localAddress() == null) {
            throw new NetException("no_address", "the phone has no network address; check the link and DHCP");
        }
        if (identity.address() == null && identity.domain() == null && (config == null || !config.hasExchange())) {
            throw new NetException("invalid", "no phone here has that number and no exchange is configured: dial number@domain or ip:address");
        }
    }

    private Call outgoingCall(PhoneNames.Identity identity, boolean consent) {
        var next = new Call(newId(), true);
        next.state = PhoneState.DIALING;
        next.peer = identity.toString();
        next.consent = consent;
        next.targets.add(new Target(identity, identity.toString(), RING_TICKS));
        clearEnded();
        calls.add(next);
        return next;
    }

    /**
     * Sends a text message under the given id (8..36 of {@code 0-9a-f-}; sending the same id again cannot
     * deliver it twice). The outcome arrives at {@link PhoneTransport#reply}. A phone with an exchange sends
     * everything but direct addresses through it.
     */
    public void sendMessage(String id, String text, String body, long sentAt) {
        var identity = PhoneNames.parse(text);
        if (identity == null) throw new NetException("invalid", "send to number, number@domain or ip:10.0.1.7");
        if (id == null || !id.matches("[0-9a-f-]{8,36}")) throw new NetException("invalid", "bad message id");
        if (!PhoneWire.isBody(body, MAX_MESSAGE_BYTES)) {
            throw new NetException("invalid", "a message is 1..500 bytes of text");
        }
        requireRequestSlot(id);
        boolean exchange = config != null && config.hasExchange();
        PhoneNames.Identity direct = null;
        String spec = null;
        if (identity.address() != null) {
            direct = identity;
        } else if (exchange) {
            spec = config.exchange() != null ? config.exchange() : config.domain();
            direct = PhoneNames.endpoint(spec);
        } else if (identity.domain() != null) {
            spec = identity.domain();
        } else {
            throw new NetException("invalid", "no phone here has that number and no exchange is configured");
        }
        var data = PhoneWire.encode("MESSAGE", id, 1, "id", id, "from", identity(), "to", identity.toString(),
                "text", body, "sentAt", Math.max(0, sentAt));
        outgoing.start(id, false, data, direct, spec);
    }

    /**
     * Asks the exchange {@code exchange} (a domain, or address[:port]) for a number. The outcome arrives at
     * {@link PhoneTransport#reply} under {@code id} (8..36 of {@code 0-9a-f-}).
     */
    public void signUp(String id, String exchange, SignupRequest request) {
        var direct = exchange == null ? null : PhoneNames.endpoint(exchange);
        if (direct == null && (exchange == null || !dev.trunkline.core.registry.DnsNames.isHostName(exchange)
                || exchange.matches("[0-9.]+"))) {
            throw new NetException("invalid", "give the exchange as a domain or an address");
        }
        if (id == null || !id.matches("[0-9a-f-]{8,36}")) throw new NetException("invalid", "bad request id");
        requireRequestSlot(id);
        var data = PhoneWire.encode("SIGNUP", id, 1, "from", identity(), "account", request.account(),
                "salt", Crypto.toHex(request.salt()), "iterations", (long) request.iterations(),
                "verifier", Crypto.toHex(request.verifier()), "name", request.name(),
                "sim", sim.isEmpty() ? null : sim);
        outgoing.start(id, true, data, direct, exchange);
        publish();
    }

    private void requireRequestSlot(String id) {
        if (transport.localAddress() == null) {
            throw new NetException("no_address", "the phone has no network address; check the link and DHCP");
        }
        if (outgoing.contains(id)) throw new NetException("in_use", "that is still being sent");
        if (outgoing.full()) throw new NetException("limit", "too many messages are still being sent");
    }

    /** A human action: take the ringing call, with consent for this side's microphone. */
    public boolean answer(String callId) {
        return answer(callId, AnswerMode.HOLD_CURRENT);
    }

    /** A human action. A call already up is put on hold, or ended. */
    public boolean answer(String callId, AnswerMode mode) {
        var call = byId(callId);
        if (call == null || call.state != PhoneState.RINGING_IN) return false;
        for (var other : List.copyOf(calls)) {
            if (other == call) continue;
            if (mode == AnswerMode.END_CURRENT || other.state != PhoneState.ACTIVE) leave(other);
            else setHeld(other, true);
        }
        call.consent = true;
        accept(call);
        publish();
        return true;
    }

    public boolean decline(String callId) {
        var call = byId(callId);
        if (call == null || call.state != PhoneState.RINGING_IN) return false;
        refuse(call, "DECLINE", "declined", null);
        publish();
        return true;
    }

    /** A human action: consent for a call that a program dialled. */
    public boolean confirm(String callId) {
        var call = byId(callId);
        if (call == null || call.state == PhoneState.RINGING_IN) return false;
        call.consent = true;
        publish();
        return true;
    }

    public void revokeConsent(String callId) {
        var call = byId(callId);
        if (call != null) call.consent = false;
        publish();
    }

    public void revokeAllConsent() {
        for (var c : calls) c.consent = false;
        publish();
    }

    /** Ends, cancels or declines the call in front; a conference this phone hosts ends as a whole. */
    public void hangup() {
        var front = front();
        if (front == null) clearEnded();
        else if (hosting()) endAll();
        else leave(front);
        publish();
    }

    /** One call: in a hosted conference this removes the member. */
    public boolean hangup(String callId) {
        var call = byId(callId);
        if (call == null) return false;
        leave(call);
        publish();
        return true;
    }

    public void hangupAll() {
        if (calls.isEmpty()) clearEnded();
        else endAll();
        publish();
    }

    private void endAll() {
        // Nobody is told about the others: everything ends together.
        for (var c : calls) {
            c.member = false;
            c.inviting = false;
            c.referredFrom = null;
        }
        for (var c : List.copyOf(calls)) leave(c);
    }

    /** Says goodbye as the call's state requires, and forgets it. */
    private void leave(Call call) {
        if (!calls.contains(call)) return;
        if (call.state == PhoneState.RINGING_IN) {
            refuse(call, "DECLINE", "declined", null);
        } else if (call.state == PhoneState.ACTIVE) {
            sendBye(call.id, ++call.seq, call.address, call.port);
            end(call, PhoneState.ENDED, "hangup");
        } else {
            cancelAttempt(call);
            end(call, PhoneState.ENDED, "cancelled");
        }
    }

    // ---- hold ----

    private Repeat request(Call c, String method, Consumer<PhoneWire.Message> done, Object... fields) {
        long seq = ++c.seq;
        var data = PhoneWire.encode(method, c.id, seq, fields);
        var repeat = new Repeat(c.id, seq, c.address, c.port, data, transport.now());
        repeat.done = done;
        add(requests, repeat);
        transport.send(c.address, c.port, data);
        return repeat;
    }

    private void setHeld(Call c, boolean held) {
        c.autoHeld = false;
        if (c.held == held) return;
        c.held = held;
        request(c, "UPDATE", null, "held", held);
    }

    /** Puts an answered call on hold: it carries no audio until the person here resumes it. */
    public boolean hold(String callId) {
        var call = byId(callId);
        if (call == null || call.state != PhoneState.ACTIVE) return false;
        setHeld(call, true);
        publish();
        return true;
    }

    /** A human action. The call which was in front is held (conference members are independent). */
    public boolean resume(String callId) {
        var call = byId(callId);
        if (call == null || call.state != PhoneState.ACTIVE || !call.held) return false;
        if (!call.member) {
            for (var other : calls) {
                // A call still ringing out cannot be put aside.
                if (other != call && !other.held && other.state != PhoneState.ACTIVE && !waiting(other)) return false;
            }
            for (var other : calls) {
                if (other != call && other.state == PhoneState.ACTIVE) setHeld(other, true);
            }
        }
        call.transfer = null;
        call.transferOffer = null;
        setHeld(call, false);
        publish();
        return true;
    }

    /** A human action: hold the call in front, resume the held one. */
    public boolean swap() {
        if (hosting()) return false;
        var front = front();
        for (var c : calls) {
            if (c != front && c.held) return resume(c.id);
        }
        return false;
    }

    // ---- conference (this phone is the host) ----

    private long memberCount() {
        return calls.stream().filter(c -> c.member || c.inviting).count();
    }

    private boolean joinable(Call c) {
        return c.state == PhoneState.ACTIVE && c.consent;
    }

    /** This phone is a member of a conference somebody else hosts. */
    private boolean guest() {
        return calls.stream().anyMatch(c -> !c.members.isEmpty());
    }

    /** A human action: joins the answered calls, or adds them to the running conference. */
    public boolean conference() {
        if (guest()) return false;
        var joining = calls.stream().filter(c -> !c.member && joinable(c)).toList();
        long already = calls.stream().filter(c -> c.member).count();
        if (joining.isEmpty() || already + joining.size() < 2 || already + joining.size() > MAX_MEMBERS) return false;
        membership++;
        for (var c : joining) {
            join(c);
            c.transfer = null;
            c.transferOffer = null;
            setHeld(c, false);
        }
        membersChanged(String.join(", ", joining.stream().map(c -> c.peer).toList()) + " joined");
        publish();
        return true;
    }

    private void join(Call c) {
        c.member = true;
        c.inviting = false;
        c.added = membership;
        c.acked = 0;
        c.sent = 0;
        c.readyAt = -1;
    }

    /** A human action: calls somebody who joins the conference on answering. */
    public String invite(String text) {
        var identity = PhoneNames.parse(text);
        if (identity == null) throw new NetException("invalid", "dial number, number@domain or ip:10.0.1.7");
        if (guest()) throw new NetException("in_use", "only the host of this conference can add people");
        boolean running = hosting();
        if (!running && (calls.size() != 1 || !joinable(calls.getFirst()))) {
            throw new NetException("in_use", "invite from an answered call or a conference");
        }
        // Without a conference yet, the call which is up will be its first member.
        long size = running ? memberCount() : 1;
        if (size >= MAX_MEMBERS) throw new NetException("limit", "the conference is full");
        requireDialable(identity);
        var next = outgoingCall(identity, true);
        next.inviting = true;
        attemptNext(next);
        publish();
        return next.id;
    }

    /** The host removes one member. */
    public boolean removeMember(String callId) {
        var call = byId(callId);
        if (call == null || !call.member && !call.inviting) return false;
        leave(call);
        publish();
        return true;
    }

    /** An invited call was answered. */
    private void arrived(Call c) {
        var others = calls.stream().filter(o -> o != c && !o.member && !o.inviting && joinable(o)).toList();
        if (others.isEmpty() && calls.stream().noneMatch(o -> o != c && o.member)) {
            c.inviting = false; // nobody left to join: an ordinary call
            return;
        }
        membership++;
        join(c);
        for (var other : others) join(other);
        membersChanged(c.peer + " joined");
    }

    /** The other members as the one behind {@code to} is told. */
    private List<CallInfo.Member> others(Call to) {
        return calls.stream().filter(c -> c != to && c.member && c.state == PhoneState.ACTIVE)
                .map(c -> new CallInfo.Member(c.peer, c.verified)).toList();
    }

    private void membersChanged(String announce) {
        for (var c : calls) {
            if (!c.member || c.state != PhoneState.ACTIVE) continue;
            c.announce = clip(announce);
            sendMembers(c);
        }
    }

    private static String clip(String text) {
        return text == null || text.length() <= MAX_ANNOUNCE ? text : text.substring(0, MAX_ANNOUNCE);
    }

    private void sendMembers(Call c) {
        int version = membership;
        c.sent = version;
        c.updating = true;
        var list = new ArrayList<Object>();
        for (var member : others(c)) list.add(Map.of("name", member.name(), "verified", member.verified()));
        request(c, "UPDATE", reply -> {
            if (c.sent == version) c.updating = false;
            if (reply != null && reply.method().equals("OK")) {
                c.acked = Math.max(c.acked, version);
                announced();
            }
        }, "members", list, "announce", c.announce);
    }

    /** A newcomer may be heard a second after every member's phone was told about them. */
    private void announced() {
        var members = calls.stream().filter(c -> c.member && c.state == PhoneState.ACTIVE).toList();
        for (var c : members) {
            if (c.readyAt < 0 && members.stream().allMatch(o -> o.acked >= c.added)) {
                c.readyAt = transport.now() + ANNOUNCE_TICKS;
            }
        }
    }

    /** A member or an invitation is gone. */
    private void memberGone(Call gone) {
        boolean pending = calls.stream().anyMatch(c -> c.inviting);
        var rest = calls.stream().filter(c -> c.member).toList();
        if (rest.size() == 1 && !pending) {
            // One left: an ordinary call again.
            var last = rest.getFirst();
            last.member = false;
            membership++;
            last.announce = clip(gone.peer + " left");
            if (last.state == PhoneState.ACTIVE) {
                request(last, "UPDATE", null, "members", List.of(), "announce", last.announce);
            }
        } else if (gone.member && !rest.isEmpty()) {
            membership++;
            membersChanged(gone.peer + " left");
            announced();
        }
    }

    // ---- transfer ----

    /** A bare number is one of our exchange; say so before handing it to somebody else. */
    private String qualified(String text) {
        var identity = PhoneNames.parse(text);
        if (identity != null && identity.address() == null && identity.domain() == null && config != null
                && config.domain() != null) {
            return identity.number() + "@" + config.domain();
        }
        return identity == null ? text : identity.toString();
    }

    private boolean transferable(Call c) {
        return c != null && joinable(c) && !"offered".equals(c.transfer) && !"connecting".equals(c.transfer);
    }

    /** A human action: ask the other side of {@code callId} to call {@code target} instead. */
    public boolean transfer(String callId, String target) {
        var call = byId(callId);
        var identity = PhoneNames.parse(target);
        if (!transferable(call) || identity == null) return false;
        var to = qualified(identity.toString());
        if (to.length() > MAX_NAME) return false;
        setHeld(call, true);
        refer(call, newId(), to, null);
        publish();
        return true;
    }

    /** A human action: connect the two calls with each other; both wait on hold until they have. */
    public boolean transferTo(String callId, String otherCallId) {
        var call = byId(callId);
        var other = byId(otherCallId);
        if (call == other || !transferable(call) || !transferable(other)) return false;
        var to = qualified(other.peer);
        if (to.length() > MAX_NAME || PhoneNames.parse(to) == null) return false;
        var bytes = new byte[16];
        TICKETS.nextBytes(bytes);
        var ticket = Crypto.toHex(bytes);
        var offer = newId();
        setHeld(call, true);
        other.autoHeld = false;
        other.held = true;
        call.transfer = "offered";
        call.transferOffer = offer;
        call.transferDeadline = transport.now() + TRANSFER_WAIT_TICKS;
        // The third party must know the ticket before anybody can show it.
        request(other, "UPDATE", reply -> {
            if (!offer.equals(call.transferOffer) || !calls.contains(call)) return;
            if (reply != null && reply.method().equals("OK")) refer(call, offer, to, ticket);
            else transferOver(call, "failed");
        }, "held", true, "expect", ticket, "from", qualified(call.peer));
        publish();
        return true;
    }

    private void refer(Call call, String offer, String to, String ticket) {
        call.transfer = "offered";
        call.transferOffer = offer;
        call.transferDeadline = transport.now() + TRANSFER_WAIT_TICKS;
        request(call, "REFER", reply -> {
            if (!offer.equals(call.transferOffer)) return;
            if (reply == null || !reply.method().equals("OK")) transferOver(call, "failed");
        }, "offer", offer, "to", to, "display", to, "ticket", ticket);
    }

    /** The transfer did not happen: the call stays, on hold, for its holder to resume. */
    private void transferOver(Call call, String state) {
        call.transfer = state;
        call.transferOffer = null;
    }

    private void report(Call call, String offer, String state) {
        request(call, "REFERRED", null, "offer", offer, "state", state);
    }

    /** A human action ("Connect"); see {@link CallOffer}. Returns the new connection's call id, or null. */
    public String connect(String offerId) {
        for (var c : List.copyOf(calls)) {
            if (c.handoverOffer != null && c.handoverOffer.equals(offerId) && c.state == PhoneState.RINGING_IN) {
                var old = byId(c.handoverOf);
                c.consent = true;
                if (old != null) {
                    c.previous = old.id;
                    old.endedAs = "transferred";
                }
                accept(c);
                if (old != null) leave(old);
                publish();
                return c.id;
            }
            var refer = c.refer;
            if (refer == null || !refer.id.equals(offerId)) continue;
            if (transport.now() >= refer.expires || calls.size() != 1 || c.state != PhoneState.ACTIVE) return null;
            try {
                requireDialable(refer.to);
            } catch (NetException e) {
                c.refer = null;
                report(c, refer.id, "failed");
                publish();
                return null;
            }
            c.refer = null;
            if (!c.held) {
                setHeld(c, true);
                c.autoHeld = true;
            }
            report(c, refer.id, "connecting");
            var next = outgoingCall(refer.to, true);
            next.ticket = refer.ticket;
            next.referredFrom = c.id;
            next.referredOffer = refer.id;
            attemptNext(next);
            publish();
            return next.id;
        }
        return null;
    }

    /** A human action ("Stay"). */
    public boolean refuseOffer(String offerId) {
        for (var c : List.copyOf(calls)) {
            if (c.handoverOffer != null && c.handoverOffer.equals(offerId)) return decline(c.id);
            if (c.refer != null && c.refer.id.equals(offerId)) {
                c.refer = null;
                report(c, offerId, "refused");
                publish();
                return true;
            }
        }
        return false;
    }

    /** Answers the menu an exchange offered. */
    public boolean digit(String callId, String digit) {
        var call = byId(callId);
        if (call == null || call.menu == null || call.menu.options().stream().noneMatch(o -> o.digit().equals(digit))) {
            return false;
        }
        var answered = call.menu;
        call.menu = null;
        call.answeredMenu = answered;
        call.ringDeadline = transport.now() + call.target.ringTicks;
        request(call, "DIGIT", reply -> call.answeredMenu = null, "d", digit);
        publish();
        return true;
    }

    public void setForward(Forward next) {
        if (Objects.equals(forward, next) && forwardAsked) return;
        forward = next;
        forwardAsked = true;
        if (config != null && config.hasExchange()) {
            stopRegistration();
            startRegistration();
        }
        publish();
    }

    public Forward confirmedForward() {
        return confirmedForward;
    }

    /**
     * The SIM whose number this phone registers, sent to the exchange with register and sign-up; "" or null for
     * none. A change registers again.
     */
    public void setSim(String simId) {
        var next = simId == null || PhoneWire.printable(simId, MAX_SIM) == null ? "" : simId;
        if (next.equals(sim)) return;
        sim = next;
        pass = "";
        if (config != null && config.hasExchange()) {
            // The password has not changed, so the costly login hash is kept.
            if (registrationLookup != null) resolver.cancel(registrationLookup);
            registrationLookup = null;
            register = null;
            registered = false;
            startRegistration();
        }
        publish();
    }

    /** The signed SIM pass of the last registration reply, or "". */
    public String pass() {
        return pass;
    }

    /** Sends a fax datagram, or a response to one, from the signalling port. */
    public String sendFax(Ip4 to, int port, byte[] data) {
        return isFax(PhoneWire.parse(data)) ? transport.send(to, port, data) : "invalid";
    }

    /** A fax, the receiving machine's request for a receipt, or an answer to either. */
    private static boolean isFax(PhoneWire.Message message) {
        if (message == null) return false;
        var re = message.text("re", 16);
        return message.method().equals("FAX") || message.method().equals("RECEIPT") || "FAX".equals(re)
                || "RECEIPT".equals(re);
    }

    /** A person's mute or unmute. Unmuting clears a program's mute too. */
    public void mute(boolean value) {
        humanMuted = value;
        if (!value) programMuted = false;
        publish();
    }

    /** A program's mute or unmute: it never reopens a microphone which a person muted. */
    public void programMute(boolean value) {
        programMuted = value;
        publish();
    }

    private boolean muted() {
        return humanMuted || programMuted;
    }

    /** The computer or block is going away: one last message, nothing is repeated. */
    public void shutdown() {
        hangupAll();
        outgoing.shutdown();
        requests.clear();
        finals.clear();
        resolver.clear();
        callers.clear();
        checkingCalls.clear();
        checkingTexts.clear();
        config = null;
        stopRegistration();
        pass = "";
    }

    private String newId() {
        var random = transport.random();
        return new UUID(random.nextLong(), random.nextLong()).toString();
    }

    private String identity() {
        if (config != null) return config.identity();
        var address = transport.localAddress();
        return address == null ? "unknown" : "ip:" + address;
    }

    private void clearEnded() {
        endedState = null;
        endedCall = endedPeer = endedDirection = endedReason = null;
        endedAddress = null;
        endedVerified = false;
    }

    private void end(Call finished, PhoneState state, String reason) {
        if (!calls.remove(finished)) return;
        count(finished);
        if (finished.recordAddress != null) {
            sendRecord(finished, "ended", finished.endedAs != null ? finished.endedAs : reason);
        }
        if (finished.lookup != null) resolver.cancel(finished.lookup);
        if (!finished.outgoing) {
            // A late copy of the INVITE must not ring again: it gets the refusal sent before, or "no_call".
            var key = new Key(finished.address, finished.port, finished.id, finished.inviteSeq);
            var earlier = answered.get(key);
            remember(key, earlier != null ? earlier.reply : PhoneWire.encode("ERROR", finished.id, finished.inviteSeq,
                    "re", "INVITE", "code", "no_call"));
        }
        var replaced = finished.referredFrom == null ? null : byId(finished.referredFrom);
        if (replaced != null) {
            // The transfer failed: the hold this person's Connect caused is taken back.
            if (replaced.autoHeld) setHeld(replaced, false);
            report(replaced, finished.referredOffer, reason.equals("declined") ? "refused" : "failed");
        }
        if (finished.member || finished.inviting) memberGone(finished);
        if (calls.isEmpty()) humanMuted = programMuted = false;
        endedState = state;
        endedCall = finished.id;
        endedPeer = finished.peer;
        endedAddress = finished.address;
        endedDirection = finished.outgoing ? "out" : "in";
        endedReason = reason;
        endedVerified = finished.verified;
        endedUntil = transport.now() + SHOW_ENDED_TICKS;
    }

    // ---- call records ----

    /**
     * Adds the time since the last count to talk or hold, as the call was then. Everything which changes a call
     * ends in {@link #publish} within the same tick, so nothing is counted under the wrong heading.
     */
    private void count(Call c) {
        long now = transport.now();
        if (c.counted >= 0) {
            if (c.countedHeld) c.heldTicks += now - c.counted;
            else c.talkTicks += now - c.counted;
        }
        c.counted = c.state == PhoneState.ACTIVE ? now : -1;
        c.countedHeld = c.held || c.heldByPeer;
        c.conferenced |= c.member || !c.members.isEmpty();
    }

    /** Whether this call is reported, decided once when it is answered. */
    private void startRecord(Call c) {
        c.recorded = true;
        c.nextRecord = transport.now() + RECORD_TICKS;
        if (!registered || !recordsWanted || exchange == null) return;
        if (c.outgoing) {
            // Only a call which our own exchange sent on: direct calls have no record.
            if (c.introducers.stream().noneMatch(i -> i.address.equals(exchange.address()) && i.port == exchange.port())) {
                return;
            }
        } else if (c.direct || c.peer.startsWith("ip:")) {
            return;
        }
        c.recordAddress = exchange.address();
        c.recordPort = exchange.port();
        c.recordFrom = identity();
        sendRecord(c, "answered", null);
    }

    /** Numbers, times and how it ended: never anything that was said, and no contacts. */
    private void sendRecord(Call c, String state, String reason) {
        long seq = ++c.seq;
        var data = PhoneWire.encode("CDR", c.id, seq, "from", c.recordFrom, "peer", c.peer, "side",
                c.outgoing ? "out" : "in", "state", state, "talk", c.talkTicks / 20, "held", c.heldTicks / 20,
                "reason", reason, "prev", c.previous, "conference", c.conferenced ? Boolean.TRUE : null);
        var repeat = new Repeat(c.id, seq, c.recordAddress, c.recordPort, data, transport.now());
        // Refused: that exchange does not record this call, so it is not asked again.
        repeat.done = reply -> {
            if (reply != null && reply.method().equals("ERROR")) c.recordAddress = null;
        };
        add(requests, repeat);
        transport.send(c.recordAddress, c.recordPort, data);
    }

    private void publish() {
        for (var c : calls) {
            count(c);
            if (c.state != PhoneState.ACTIVE) continue;
            if (!c.recorded) {
                startRecord(c);
            } else if (c.recordAddress != null && transport.now() >= c.nextRecord) {
                c.nextRecord = transport.now() + RECORD_TICKS;
                sendRecord(c, "up", null);
            }
        }
        var next = status();
        if (!Objects.equals(next, published)) {
            published = next;
            transport.changed(next);
        }
        var list = calls();
        var offers = offers();
        if (list.equals(publishedCalls) && offers.equals(publishedOffers)) return;
        var before = publishedCalls;
        var offered = publishedOffers;
        publishedCalls = list;
        publishedOffers = offers;
        transport.callsChanged(list);
        for (var info : list) {
            var old = before.stream().filter(b -> b.callId().equals(info.callId())).findFirst().orElse(null);
            if (info.queued() != null && (old == null || !info.queued().equals(old.queued()))) {
                transport.queued(info.callId(), info.queued());
            }
            if (info.menu() != null && (old == null || !info.menu().equals(old.menu()))) {
                transport.menu(info.callId(), info.menu());
            }
            var members = old == null ? List.<CallInfo.Member>of() : old.members();
            if (!info.members().equals(members)) {
                var c = byId(info.callId());
                transport.members(info.callId(), info.members(), c == null ? null : c.announce);
            }
        }
        for (var offer : offers) {
            if (offered.stream().noneMatch(o -> o.offerId().equals(offer.offerId()))) transport.offer(offer);
        }
    }

    // ---- caller ----

    /** Takes the next target of the hunt list, or ends the call with the last failure. */
    private void attemptNext(Call current) {
        current.invite = null;
        current.address = null;
        current.provisional = false;
        current.state = PhoneState.DIALING;
        current.queued = null;
        current.queuedSince = -1;
        current.menu = null;
        current.answeredMenu = null;
        var target = current.targets.poll();
        if (target == null) {
            var reason = current.lastFailure;
            end(current, reason.equals("busy") ? PhoneState.BUSY : PhoneState.ENDED, reason);
            return;
        }
        current.target = target;
        current.ringDeadline = transport.now() + target.ringTicks;
        var identity = target.identity;
        current.viaOwn = false;
        current.askingOwn = false;
        if (identity.address() != null) {
            invite(current, identity.address(), identity.port());
            return;
        }
        var domain = identity.domain();
        boolean own = config != null && config.hasExchange() && (domain == null || domain.equals(config.domain()));
        current.askingOwn = own;
        if (!own && domain != null && !current.askedOwn && current.proof == null && registered && exchange != null) {
            // Another exchange: ask ours first, so that it can vouch for us (commerce.md 7).
            current.viaOwn = true;
            current.askingOwn = true;
            current.askedOwn = true;
            invite(current, exchange.address(), exchange.port());
        } else if (own) {
            current.askedOwn = true;
            var spec = config.exchange() != null ? config.exchange() : config.domain();
            var direct = PhoneNames.endpoint(spec);
            if (direct != null) invite(current, direct.address(), direct.port());
            else lookup(current, spec);
        } else if (domain != null) {
            lookup(current, domain);
        } else {
            fail(current, "not_found");
        }
    }

    private void lookup(Call current, String domain) {
        current.lookup = resolver.find(domain, (found, error) -> {
            if (!calls.contains(current)) return;
            current.lookup = null;
            if (found != null) invite(current, found.address(), found.port());
            else fail(current, error);
        });
    }

    private void fail(Call current, String reason) {
        if (current.viaOwn && !"denied".equals(reason)) {
            // Our own exchange will not help: ring the other exchange directly, unproved.
            current.viaOwn = false;
            current.targets.addFirst(current.target);
        }
        current.lastFailure = reason;
        attemptNext(current);
    }

    private void invite(Call current, Ip4 address, int port) {
        if (!current.tried.add(address + " " + port + " " + current.target.to)) {
            fail(current, "loop");
            return;
        }
        current.address = address;
        current.port = port;
        current.attemptSeq = ++current.seq;
        var data = PhoneWire.encode("INVITE", current.id, current.attemptSeq, "from", identity(), "to", current.target.to,
                "id", current.proof,
                // Only a phone is shown a handover ticket, never an exchange on the way.
                "ticket", current.target.identity.address() != null ? current.ticket : null);
        current.invite = new Repeat(current.id, current.attemptSeq, address, port, data, transport.now());
        var error = transport.send(address, port, data);
        if ("no_route".equals(error) || "no_address".equals(error) || "link_down".equals(error)) fail(current, error);
    }

    /** Gives up on the current attempt, telling whoever was invited. */
    private void cancelAttempt(Call current) {
        if (current.lookup != null) {
            resolver.cancel(current.lookup);
            current.lookup = null;
        }
        if (current.invite == null) return;
        abandon(current);
        long seq = ++current.seq;
        var data = PhoneWire.encode("CANCEL", current.id, seq);
        add(requests, new Repeat(current.id, seq, current.address, current.port, data, transport.now()));
        transport.send(current.address, current.port, data);
    }

    private void abandon(Call current) {
        put(abandoned, new Key(current.address, current.port, current.id, current.attemptSeq),
                transport.now() + TRANSACTION_MEMORY);
        current.invite = null;
    }

    /** Whether the current attempt asks an exchange rather than a phone. */
    private static boolean atExchange(Call current) {
        return current.target != null && current.target.identity.address() == null;
    }

    private void redirect(Call current, PhoneWire.Message message) {
        var proof = message.text("id", Signed.MAX_TOKEN);
        // Only our own exchange can speak for us.
        if (current.askingOwn && proof != null) current.proof = proof;
        current.viaOwn = false;
        limit(current, message.number("maxSeconds", 0));
        var ring = (int) Math.clamp(message.number("ringSeconds", RING_TICKS / 20), 5, RING_TICKS / 20) * 20;
        var next = new ArrayList<Target>();
        for (var text : message.targets()) {
            var identity = PhoneNames.parse(text);
            if (identity == null) continue;
            var asked = current.target.identity.domain();
            // A bare number belongs to the exchange that named it.
            if (identity.address() == null && identity.domain() == null && asked != null) {
                identity = new PhoneNames.Identity(identity.number(), asked, null, 0);
            }
            next.add(new Target(identity, identity.address() != null ? current.target.to : identity.toString(), ring));
        }
        if (atExchange(current) && current.introducers.size() < MAX_REDIRECTS) {
            current.introducers.add(new Introducer(current.address, current.port, current.target.identity.domain(),
                    current.target.to));
        }
        if (++current.redirects > MAX_REDIRECTS) {
            current.targets.clear();
            fail(current, "too_many_redirects");
            return;
        }
        // The new targets come before what is left of the earlier list.
        for (int i = next.size() - 1; i >= 0; i--) current.targets.addFirst(next.get(i));
        while (current.targets.size() > MAX_HUNT) current.targets.removeLast();
        if (next.isEmpty()) current.lastFailure = "not_found";
        attemptNext(current);
    }

    // ---- callee ----

    private void accept(Call current) {
        current.state = PhoneState.ACTIVE;
        current.handoverOffer = null;
        current.handoverOf = null;
        var data = PhoneWire.encode("OK", current.id, current.inviteSeq, "re", "INVITE");
        current.accept = new Repeat(current.id, current.inviteSeq, current.address, current.port, data, transport.now());
        startMedia(current);
        transport.send(current.address, current.port, data);
    }

    /** The least of what the exchanges on the way allow; anything but 1..86400 is no limit. */
    private static void limit(Call current, long seconds) {
        if (seconds >= 1 && seconds <= 86_400 && (current.maxSeconds == 0 || seconds < current.maxSeconds)) {
            current.maxSeconds = (int) seconds;
        }
    }

    private void startMedia(Call current) {
        if (current.maxSeconds > 0) current.endsAt = transport.now() + current.maxSeconds * 20L;
        current.lastHeard = transport.now();
        current.nextKeepalive = transport.now() + KEEPALIVE_TICKS;
    }

    /** A final refusal of the ringing call, repeated until acknowledged. */
    private void refuse(Call current, String method, String reason, String code) {
        var data = PhoneWire.encode(method, current.id, current.inviteSeq, "re", "INVITE", "code", code);
        add(finals, new Repeat(current.id, current.inviteSeq, current.address, current.port, data, transport.now()));
        remember(new Key(current.address, current.port, current.id, current.inviteSeq), data);
        transport.send(current.address, current.port, data);
        end(current, PhoneState.ENDED, reason);
    }

    /** A member picked the ringing call up: the exchange which introduced it moves it to them. */
    private void pickup(Ip4 from, int port, PhoneWire.Message message) {
        var current = byId(message.call());
        if (current == null || !current.outgoing || current.state == PhoneState.ACTIVE || current.pickedUp
                || current.redirects >= MAX_REDIRECTS) {
            return;
        }
        var by = current.introducers.stream().filter(i -> i.address.equals(from) && i.port == port).findFirst()
                .orElse(null);
        if (by == null) return;
        var next = new ArrayList<Target>();
        for (var text : message.targets()) {
            var identity = PhoneNames.parse(text);
            if (identity == null) continue;
            if (identity.address() == null && identity.domain() == null && by.domain != null) {
                identity = new PhoneNames.Identity(identity.number(), by.domain, null, 0);
            }
            next.add(new Target(identity, identity.address() != null ? by.to : identity.toString(), RING_TICKS));
        }
        if (next.isEmpty()) return;
        current.pickedUp = true;
        limit(current, message.number("maxSeconds", 0));
        current.redirects++;
        transport.send(from, port, PhoneWire.encode("ACK", current.id, message.seq()));
        cancelAttempt(current);
        current.targets.clear();
        current.targets.addAll(next);
        attemptNext(current);
    }

    // ---- receiving ----

    /** A signalling datagram. Malformed or unexpected input is ignored or answered, never an error. */
    public void receive(Ip4 from, int port, byte[] data) {
        var message = PhoneWire.parse(data);
        if (message == null) return;
        if (isFax(message)) {
            var sender = message.method().equals("FAX") ? message.text("from", 128) : null;
            if (sender != null && !transport.accepts(CallFilter.Kind.FAX, sender, false)) {
                reply(from, port, PhoneWire.encode("ERROR", message.call(), message.seq(), "re", "FAX",
                        "code", "unavailable"));
                return;
            }
            transport.fax(from, port, data);
            return;
        }
        switch (message.method()) {
            case "INVITE" -> onInvite(from, port, message);
            case "ACK" -> onAck(from, port, message);
            case "BYE" -> onBye(from, port, message);
            case "CANCEL" -> onCancel(from, port, message);
            case "KEEPALIVE" -> onKeepalive(from, port, message);
            case "MESSAGE" -> onMessage(from, port, message);
            case "UPDATE", "REFER", "REFERRED" -> onWithinCall(from, port, message);
            case "TRYING", "RINGING", "OK", "BUSY", "DECLINE", "REDIRECT", "CHALLENGE", "ERROR", "QUEUED", "MENU" ->
                    onResponse(from, port, message);
            default -> {
                // REGISTER and DIGIT are for exchanges, which are programs.
            }
        }
        publish();
    }

    private void onWithinCall(Ip4 from, int port, PhoneWire.Message message) {
        var method = message.method();
        var c = find(from, port, message);
        if (c == null) {
            reply(from, port, PhoneWire.encode("ERROR", message.call(), message.seq(), "re", method, "code", "no_call"));
            return;
        }
        // Before the call is answered here there is nothing to change; the sender asks again.
        if (c.state != PhoneState.ACTIVE) return;
        c.lastHeard = transport.now();
        transport.send(from, port, PhoneWire.encode("OK", c.id, message.seq(), "re", method));
        switch (method) {
            case "UPDATE" -> onUpdate(c, message);
            case "REFER" -> onRefer(c, message);
            default -> onReferred(c, message);
        }
    }

    private void onUpdate(Call c, PhoneWire.Message message) {
        long seq = message.seq();
        var held = message.flag("held");
        if (held != null && seq > c.heldSeq) {
            c.heldSeq = seq;
            c.heldByPeer = held;
        }
        // Only the host of a conference names members. Somebody who is a member of ours and names some as well
        // means two conferences contain each other: who hears whom could not be shown, so that call ends.
        var list = message.list("members");
        if (list != null && c.member && !list.isEmpty() && seq > c.membersSeq) {
            leave(c);
            return;
        }
        if (list != null && !c.member && seq > c.membersSeq) {
            c.membersSeq = seq;
            var members = new ArrayList<CallInfo.Member>();
            for (var element : list) {
                if (members.size() == MAX_MEMBERS) break;
                if (element instanceof Map<?, ?> map && PhoneWire.printable(map.get("name"), MAX_NAME) instanceof String name) {
                    // The host's word for somebody is worth no more than what we know about the host.
                    members.add(new CallInfo.Member(name, c.verified && Boolean.TRUE.equals(map.get("verified"))));
                }
            }
            c.members = List.copyOf(members);
            c.announce = message.text("announce", MAX_ANNOUNCE);
            // A member of somebody's conference hosts none of their own: invitations still ringing are taken back.
            if (!members.isEmpty()) {
                for (var other : List.copyOf(calls)) {
                    if (other.inviting) leave(other);
                }
            }
        }
        var ticket = message.text("expect", 32);
        var expected = message.text("from", MAX_NAME);
        if (ticket != null && ticket.matches("[0-9a-f]{32}") && expected != null && seq > c.expectSeq) {
            c.expectSeq = seq;
            c.expect = new Expect(ticket, expected, transport.now() + TICKET_TICKS);
        }
    }

    private void onRefer(Call c, PhoneWire.Message message) {
        var offer = message.text("offer", 36);
        var to = message.text("to", MAX_NAME);
        var identity = to == null ? null : PhoneNames.parse(to);
        if (offer == null || !offer.matches("[0-9a-f-]{8,36}") || identity == null || message.seq() <= c.referSeq
                || hosting() || c.refer != null && c.refer.id.equals(offer)
                || !rateAllowed(offerRates, c.address, OFFERS_PER_MINUTE)) {
            return;
        }
        c.referSeq = message.seq();
        var display = message.text("display", MAX_NAME);
        var ticket = message.text("ticket", 32);
        c.refer = new Refer(offer, identity, display == null ? to : display,
                ticket != null && ticket.matches("[0-9a-f]{32}") ? ticket : null, transport.now() + OFFER_TICKS);
    }

    private void onReferred(Call c, PhoneWire.Message message) {
        var offer = message.text("offer", 36);
        var state = message.text("state", 16);
        if (offer == null || !offer.equals(c.transferOffer) || state == null) return;
        switch (state) {
            case "connecting" -> {
                c.transfer = state;
                c.transferDeadline = transport.now() + RING_TICKS * 2;
            }
            case "connected" -> {
                sendBye(c.id, ++c.seq, c.address, c.port);
                end(c, PhoneState.ENDED, "transferred");
            }
            case "refused", "failed", "expired" -> transferOver(c, state);
            default -> {
            }
        }
    }

    public void receiveDns(Ip4 from, int port, byte[] data) {
        resolver.receive(from, port, data);
        callers.receive(from, port, data);
        publish();
    }

    /** Replies to strangers are limited, so that a flood cannot use up this phone's sending budget. */
    private void reply(Ip4 to, int port, byte[] data) {
        long now = transport.now();
        replyTokens = Math.min(REPLY_BURST, replyTokens + (now - replyTokensAt) / 4.0);
        replyTokensAt = now;
        if (replyTokens < 1) return;
        replyTokens--;
        transport.send(to, port, data);
    }

    private void remember(Key key, byte[] reply) {
        put(answered, key, new Remembered(reply, transport.now() + TRANSACTION_MEMORY));
    }

    private static <K, V> void put(LinkedHashMap<K, V> table, K key, V value) {
        put(table, key, value, TABLE);
    }

    private static <K, V> void put(LinkedHashMap<K, V> table, K key, V value, int max) {
        table.remove(key);
        if (table.size() >= max) table.remove(table.keySet().iterator().next());
        table.put(key, value);
    }

    private static void add(List<Repeat> list, Repeat repeat) {
        if (list.size() >= TABLE) list.removeFirst();
        list.add(repeat);
    }

    private void onInvite(Ip4 from, int port, PhoneWire.Message message) {
        var key = new Key(from, port, message.call(), message.seq());
        var caller = message.text("from", 128);
        if (caller == null) return;
        var call = find(from, port, message);
        if (call != null && !call.outgoing) {
            if (message.seq() != call.inviteSeq) return;
            if (call.state == PhoneState.RINGING_IN) {
                transport.send(from, port, PhoneWire.encode("RINGING", call.id, call.inviteSeq, "re", "INVITE"));
            } else if (call.accept != null) {
                transport.send(from, port, call.accept.data);
            }
            return;
        }
        var earlier = answered.get(key);
        if (earlier != null) {
            reply(from, port, earlier.reply);
            return;
        }
        if (cancelled.containsKey(new Key(from, port, message.call(), 0))) return;
        var token = message.text("id", Signed.MAX_TOKEN);
        // Only a call that could ring is worth checking; the phone shows nothing until the answer is in.
        if (token != null && (canRing() || glare(from, port, message) != null)) {
            var trying = PhoneWire.encode("TRYING", message.call(), message.seq(), "re", "INVITE");
            if (checkingCalls.contains(key)) {
                reply(from, port, trying);
                return;
            }
            if (checkingCalls.size() < CallerCheck.MAX_PENDING && !callers.full()
                    && rateAllowed(checkRates, from, RINGS_PER_MINUTE)) {
                checkingCalls.add(key);
                reply(from, port, trying);
                var id = message.call();
                var address = from.toString();
                var max = new AtomicLong();
                callers.check(token, "call", caller, signed -> {
                    var mine = id.equals(signed.get("call")) && address.equals(signed.get("ip"))
                            && caller.equals(signed.get("from"));
                    if (mine && signed.get("maxSeconds") instanceof Number seconds) max.set(seconds.longValue());
                    return mine;
                }, verified -> {
                    checkingCalls.remove(key);
                    ring(from, port, message, caller, verified, verified ? max.get() : 0);
                    publish();
                });
                return;
            }
        }
        ring(from, port, message, caller, false, 0);
    }

    /** Only when we are inviting that very phone: an exchange we are asking cannot take over the call. */
    private Call glare(Ip4 from, int port, PhoneWire.Message message) {
        for (var c : calls) {
            if (c.outgoing && c.state != PhoneState.ACTIVE && c.target.identity.address() != null
                    && from.equals(c.address) && port == c.port && !c.id.equals(message.call())) {
                return c;
            }
        }
        return null;
    }

    /** Free, or talking on exactly one call with room for one to wait. A group pick-up makes way too. */
    private boolean canRing() {
        if (calls.isEmpty()) return true;
        if (calls.size() != 1 || hosting()) return false;
        var only = calls.getFirst();
        return only.state == PhoneState.ACTIVE || pickingUp(only);
    }

    /** We dialled {@code *8<number>}: the call we asked for is about to ring here. */
    private static boolean pickingUp(Call c) {
        return c.outgoing && c.state != PhoneState.ACTIVE && c.peer.startsWith("*8");
    }

    private void ring(Ip4 from, int port, PhoneWire.Message message, String caller, boolean verified, long maxSeconds) {
        var key = new Key(from, port, message.call(), message.seq());
        // While the caller was checked it may have given up.
        if (answered.containsKey(key) || cancelled.containsKey(new Key(from, port, message.call(), 0))
                || byId(message.call()) != null) {
            return;
        }
        boolean adopted = false;
        boolean consent = false;
        var mine = glare(from, port, message);
        boolean invited = false;
        long allowed = maxSeconds;
        if (mine != null) {
            // Both dialled each other. The smaller call id survives; the other side gives its call up.
            if (mine.id.compareTo(message.call()) < 0) {
                reply(from, port, PhoneWire.encode("TRYING", message.call(), message.seq(), "re", "INVITE"));
                return;
            }
            if (mine.maxSeconds > 0 && (allowed <= 0 || mine.maxSeconds < allowed)) allowed = mine.maxSeconds;
            consent = mine.consent; // this person already asked for a call with exactly this phone
            invited = mine.inviting; // and, with "Add person", for them to join the conference
            adopted = true;
            cancelAttempt(mine);
            calls.remove(mine);
        } else if (!canRing() || !ringAllowed(from)) {
            var busy = PhoneWire.encode("BUSY", message.call(), message.seq(), "re", "INVITE");
            remember(key, busy);
            reply(from, port, busy);
            return;
        } else if (!transport.accepts(CallFilter.Kind.CALL, caller, verified)) {
            var refused = PhoneWire.encode("ERROR", message.call(), message.seq(), "re", "INVITE",
                    "code", "unavailable");
            remember(key, refused);
            reply(from, port, refused);
            return;
        } else if (!calls.isEmpty() && pickingUp(calls.getFirst())) {
            leave(calls.getFirst());
        }
        var incoming = new Call(message.call(), false);
        incoming.state = PhoneState.RINGING_IN;
        incoming.peer = caller;
        var dialled = message.text("to", 128);
        incoming.direct = dialled != null && dialled.startsWith("ip:");
        incoming.verified = verified;
        limit(incoming, allowed);
        incoming.address = from;
        incoming.port = port;
        incoming.inviteSeq = message.seq();
        incoming.seq = 0;
        incoming.ringDeadline = transport.now() + RING_TICKS;
        redeem(incoming, message.text("ticket", 32));
        clearEnded();
        calls.add(incoming);
        if (adopted) {
            incoming.consent = consent;
            accept(incoming);
            if (invited) {
                incoming.inviting = true;
                arrived(incoming);
            }
        } else {
            transport.send(from, port, PhoneWire.encode("RINGING", incoming.id, incoming.inviteSeq, "re", "INVITE"));
        }
    }

    /** A ticket is worth one offer; anything else is an ordinary call. */
    private void redeem(Call incoming, String ticket) {
        if (ticket == null) return;
        for (var c : calls) {
            if (c.expect != null && transport.now() < c.expect.expires && MessageDigest.isEqual(
                    c.expect.ticket.getBytes(StandardCharsets.US_ASCII), ticket.getBytes(StandardCharsets.US_ASCII))) {
                c.expect = null;
                incoming.handoverOf = c.id;
                incoming.handoverOffer = newId();
                return;
            }
        }
    }

    private boolean ringAllowed(Ip4 from) {
        return rateAllowed(rings, from, RINGS_PER_MINUTE);
    }

    private boolean rateAllowed(LinkedHashMap<Ip4, ArrayDeque<Long>> table, Ip4 from, int perMinute) {
        var times = table.get(from);
        if (times == null) {
            times = new ArrayDeque<>();
            put(table, from, times);
        }
        while (!times.isEmpty() && transport.now() - times.peek() >= 1200) times.poll();
        if (times.size() >= perMinute) return false;
        times.add(transport.now());
        return true;
    }

    private void onAck(Ip4 from, int port, PhoneWire.Message message) {
        finals.removeIf(r -> r.call.equals(message.call()) && r.seq == message.seq() && r.from(from, port));
        var call = find(from, port, message);
        if (call != null && !call.outgoing && message.seq() == call.inviteSeq && call.accept != null) {
            call.accept.nextAt = Long.MAX_VALUE;
            call.lastHeard = transport.now();
        }
    }

    private void onBye(Ip4 from, int port, PhoneWire.Message message) {
        var ok = PhoneWire.encode("OK", message.call(), message.seq(), "re", "BYE");
        var call = find(from, port, message);
        if (call != null) {
            transport.send(from, port, ok);
            end(call, PhoneState.ENDED, "hangup");
        } else {
            reply(from, port, ok);
        }
    }

    private void onCancel(Ip4 from, int port, PhoneWire.Message message) {
        var ok = PhoneWire.encode("OK", message.call(), message.seq(), "re", "CANCEL");
        var call = find(from, port, message);
        if (call != null && !call.outgoing) {
            transport.send(from, port, ok);
            put(cancelled, new Key(from, port, message.call(), 0), transport.now() + TRANSACTION_MEMORY);
            end(call, PhoneState.ENDED, "cancelled");
        } else {
            // It may have overtaken its INVITE, which must then not ring.
            put(cancelled, new Key(from, port, message.call(), 0), transport.now() + TRANSACTION_MEMORY);
            reply(from, port, ok);
        }
    }

    private void onKeepalive(Ip4 from, int port, PhoneWire.Message message) {
        var call = find(from, port, message);
        if (call != null) {
            call.lastHeard = transport.now();
            // Only an answering caller sends these, so the OK has arrived.
            if (!call.outgoing && call.accept != null) call.accept.nextAt = Long.MAX_VALUE;
        } else {
            reply(from, port, PhoneWire.encode("ERROR", message.call(), message.seq(), "re", "KEEPALIVE",
                    "code", "no_call"));
        }
    }

    private void onMessage(Ip4 from, int port, PhoneWire.Message message) {
        var id = message.text("id", 36);
        var sender = message.text("from", 128);
        var to = message.text("to", 128);
        var body = message.body("text", MAX_MESSAGE_BYTES);
        if (id == null || !id.equals(message.call()) || sender == null || PhoneNames.parse(sender) == null
                || to == null || body == null) {
            reply(from, port, PhoneWire.encode("ERROR", message.call(), message.seq(), "re", "MESSAGE",
                    "code", "invalid"));
            return;
        }
        var ok = PhoneWire.encode("OK", message.call(), message.seq(), "re", "MESSAGE", "id", id,
                "state", "delivered");
        long now = transport.now();
        received.values().removeIf(expires -> now >= expires);
        var key = sender + " " + id;
        if (received.containsKey(key)) {
            reply(from, port, ok);
            return;
        }
        if (checkingTexts.contains(key)) return; // repeated while we check it: it is answered afterwards
        var refusal = !transport.acceptsMessages() ? "unsupported"
                : !rateAllowed(messageRates, from, MESSAGES_PER_MINUTE) ? "rate_limited" : null;
        if (refusal != null) {
            reply(from, port, PhoneWire.encode("ERROR", message.call(), message.seq(), "re", "MESSAGE",
                    "id", id, "code", refusal));
            return;
        }
        var token = message.text("signed", Signed.MAX_TOKEN);
        // Signed for somebody else (a text passed on to us) proves nothing here.
        if (token == null || config == null || !to.equals(config.identity()) || checkingTexts.size() >= CallerCheck.MAX_PENDING || callers.full()) {
            deliver(from, port, message, false, ok);
            return;
        }
        var hash = Crypto.toHex(Crypto.sha256(body.getBytes(StandardCharsets.UTF_8)));
        checkingTexts.add(key);
        callers.check(token, "text", sender, signed -> id.equals(signed.get("id")) && sender.equals(signed.get("from"))
                && to.equals(signed.get("to")) && hash.equals(signed.get("hash")), verified -> {
            checkingTexts.remove(key);
            deliver(from, port, message, verified, ok);
        });
    }

    private void deliver(Ip4 from, int port, PhoneWire.Message message, boolean verified, byte[] ok) {
        var id = message.text("id", 36);
        var sender = message.text("from", 128);
        put(received, sender + " " + id, transport.now() + MESSAGE_MEMORY, MESSAGE_TABLE);
        if (!transport.accepts(CallFilter.Kind.TEXT, sender, verified)) {
            // Taken and dropped: a refusal would leave it at the exchange to be retried, and tell of the block.
            transport.send(from, port, ok);
            return;
        }
        boolean fromExchange = registered && exchange != null && from.equals(exchange.address())
                && port == exchange.port();
        transport.message(new PhoneMessage(id, sender, message.text("to", 128),
                message.body("text", MAX_MESSAGE_BYTES), Math.max(0, message.number("sentAt", 0)), from,
                fromExchange, verified));
        transport.send(from, port, ok);
    }

    private void onResponse(Ip4 from, int port, PhoneWire.Message message) {
        if (outgoing.response(from, port, message)) return;
        if (register != null && message.call().equals(register.call)) {
            if (register.from(from, port) && message.seq() == register.seq) onRegistration(message);
            return;
        }
        for (var request : List.copyOf(requests)) {
            if (request.call.equals(message.call()) && request.seq == message.seq() && request.from(from, port)) {
                requests.remove(request);
                if (request.done != null) request.done.accept(message);
                return;
            }
        }
        var method = message.method();
        if (method.equals("REDIRECT") && Boolean.TRUE.equals(message.flag("pickup"))) {
            pickup(from, port, message);
            return;
        }
        var call = find(from, port, message);
        if (call != null) {
            if (method.equals("ERROR") && "no_call".equals(message.text("code", 32))) {
                if (call.state == PhoneState.ACTIVE) end(call, PhoneState.ENDED, "peer_lost");
                return;
            }
            if (call.outgoing && message.seq() == call.attemptSeq) {
                onInviteResponse(call, message);
                return;
            }
        }
        var key = new Key(from, port, message.call(), message.seq());
        if (!abandoned.containsKey(key)) return;
        if (method.equals("OK")) {
            // Answered after we had given up: acknowledge and hang up.
            transport.send(from, port, PhoneWire.encode("ACK", message.call(), message.seq()));
            if (call == null && requests.stream().noneMatch(r -> r.call.equals(message.call()) && r.from(from, port))) {
                sendBye(message.call(), message.seq() + 1000, from, port);
            }
        } else if (!method.equals("TRYING") && !method.equals("RINGING") && !method.equals("QUEUED")
                && !method.equals("MENU")) {
            transport.send(from, port, PhoneWire.encode("ACK", message.call(), message.seq()));
        }
    }

    private void onInviteResponse(Call current, PhoneWire.Message message) {
        var method = message.method();
        var ack = PhoneWire.encode("ACK", current.id, message.seq());
        if (current.state == PhoneState.ACTIVE) {
            if (method.equals("OK")) transport.send(current.address, current.port, ack);
            return;
        }
        if (current.invite == null) return;
        switch (method) {
            case "TRYING" -> current.provisional = true;
            case "RINGING" -> {
                current.provisional = true;
                current.state = PhoneState.RINGING_OUT;
                current.queued = null;
                current.menu = null;
            }
            case "QUEUED" -> onQueued(current, message);
            case "MENU" -> onMenu(current, message);
            case "OK" -> {
                transport.send(current.address, current.port, ack);
                current.state = PhoneState.ACTIVE;
                current.invite = null;
                current.targets.clear();
                current.queued = null;
                current.menu = null;
                startMedia(current);
                var replaced = current.referredFrom == null ? null : byId(current.referredFrom);
                current.previous = current.referredFrom;
                current.referredFrom = null;
                if (replaced != null) {
                    replaced.endedAs = "transferred";
                    report(replaced, current.referredOffer, "connected");
                }
                if (current.inviting) arrived(current);
            }
            case "REDIRECT" -> {
                transport.send(current.address, current.port, ack);
                abandon(current);
                redirect(current, message);
            }
            case "BUSY", "DECLINE", "ERROR" -> {
                transport.send(current.address, current.port, ack);
                abandon(current);
                var code = message.text("code", 32);
                fail(current, method.equals("BUSY") ? "busy"
                        : method.equals("DECLINE") ? "declined"
                        : code != null && code.matches("[a-z_]+") ? code : "error");
            }
            default -> {
            }
        }
    }

    /** Waiting at an exchange: the ring timeout starts again after the last of these. */
    private void waitingAtExchange(Call current) {
        current.provisional = true;
        current.state = PhoneState.RINGING_OUT;
        current.ringDeadline = transport.now() + current.target.ringTicks;
    }

    private void onQueued(Call current, PhoneWire.Message message) {
        var text = message.body("text", MAX_EXCHANGE_TEXT);
        if (!atExchange(current) || text == null) return;
        waitingAtExchange(current);
        current.menu = null;
        if (current.queuedSince < 0) current.queuedSince = transport.now();
        current.queued = new CallInfo.Queued((int) Math.clamp(message.number("position", 0), 0, 1000), text);
    }

    private void onMenu(Call current, PhoneWire.Message message) {
        var text = message.body("text", MAX_EXCHANGE_TEXT);
        var list = message.list("options");
        if (!atExchange(current) || text == null || list == null || list.size() > 10) return;
        var options = new ArrayList<CallInfo.Menu.Option>();
        for (var element : list) {
            if (element instanceof Map<?, ?> map && map.get("d") instanceof String d && d.matches("[0-9]")
                    && map.get("label") instanceof String label && PhoneWire.isBody(label, MAX_LABEL)) {
                options.add(new CallInfo.Menu.Option(d, label));
            }
        }
        var menu = new CallInfo.Menu(text, options);
        // A late copy of the menu which was just answered.
        if (options.isEmpty() || menu.equals(current.answeredMenu)) return;
        if (!menu.equals(current.menu)) current.menuSince = transport.now();
        waitingAtExchange(current);
        // Menus count towards the longest wait too, so that changing ones cannot go on for ever.
        if (current.queuedSince < 0) current.queuedSince = transport.now();
        current.queued = null;
        current.menu = menu;
    }

    private void sendBye(String id, long seq, Ip4 address, int port) {
        var data = PhoneWire.encode("BYE", id, seq);
        add(requests, new Repeat(id, seq, address, port, data, transport.now()));
        transport.send(address, port, data);
    }

    // ---- time ----

    private boolean due(Repeat repeat) {
        long now = transport.now();
        if (now < repeat.nextAt) return false;
        repeat.interval = Math.min(RETRY_MAX, repeat.interval * 2);
        repeat.nextAt = now + repeat.interval;
        return true;
    }

    private void repeat(List<Repeat> list) {
        for (var entry : List.copyOf(list)) {
            if (transport.now() >= entry.deadline) {
                list.remove(entry);
                if (entry.done != null) entry.done.accept(null);
            } else if (due(entry)) {
                transport.send(entry.address, entry.port, entry.data);
            }
        }
    }

    public void tick() {
        long now = transport.now();
        resolver.tick();
        outgoing.tick();
        callers.tick();
        repeat(requests);
        repeat(finals);
        // Every phone is ticked every tick and is usually idle: an empty table costs not even its test.
        if (!answered.isEmpty()) answered.values().removeIf(r -> now >= r.expires);
        if (!cancelled.isEmpty()) cancelled.values().removeIf(expires -> now >= expires);
        if (!abandoned.isEmpty()) abandoned.values().removeIf(expires -> now >= expires);
        for (var call : List.copyOf(calls)) {
            if (calls.contains(call)) tickCall(call);
        }
        if (calls.isEmpty() && endedState != null && now >= endedUntil) clearEnded();
        tickRegistration();
        publish();
    }

    private void tickCall(Call current) {
        long now = transport.now();
        if (current.state == PhoneState.ACTIVE) {
            if (now >= current.endsAt) {
                sendBye(current.id, ++current.seq, current.address, current.port);
                end(current, PhoneState.ENDED, "time_limit");
                return;
            }
            var accept = current.accept;
            if (accept != null && accept.nextAt != Long.MAX_VALUE) {
                if (now >= accept.deadline) {
                    sendBye(current.id, ++current.seq, current.address, current.port);
                    end(current, PhoneState.ENDED, "timeout");
                    return;
                }
                if (due(accept)) transport.send(accept.address, accept.port, accept.data);
            }
            if (now - current.lastHeard >= SILENCE_TICKS) {
                var reason = current.sendError != null ? current.sendError : "timeout";
                sendBye(current.id, ++current.seq, current.address, current.port);
                end(current, PhoneState.ENDED, reason);
                return;
            }
            if (current.refer != null && now >= current.refer.expires) {
                report(current, current.refer.id, "expired");
                current.refer = null;
            }
            if (current.transferOffer != null && now >= current.transferDeadline) transferOver(current, "expired");
            if (now >= current.nextKeepalive) {
                current.nextKeepalive = now + KEEPALIVE_TICKS;
                current.sendError = transport.send(current.address, current.port,
                        PhoneWire.encode("KEEPALIVE", current.id, ++current.seq));
                // A member which missed the list is told again; until then it stays silent.
                if (current.member && !current.updating && current.acked < current.sent) sendMembers(current);
            }
        } else if (current.state == PhoneState.RINGING_IN) {
            if (now >= current.ringDeadline) refuse(current, "ERROR", "missed", "no_answer");
        } else {
            String over = current.menu != null && now - current.menuSince >= MENU_TICKS ? "no_choice"
                    : current.queuedSince >= 0 && now - current.queuedSince >= QUEUE_TICKS ? "queue_timeout"
                    : now >= current.ringDeadline
                            ? current.state == PhoneState.RINGING_OUT ? "no_answer" : "timeout" : null;
            if (over != null) {
                cancelAttempt(current);
                fail(current, over);
                return;
            }
            var invite = current.invite;
            if (invite == null) return;
            if (!current.provisional && now >= invite.deadline) {
                abandon(current);
                fail(current, "timeout");
            } else if (due(invite)) {
                // Also after TRYING or RINGING, so that a lost final answer is asked for again.
                transport.send(invite.address, invite.port, invite.data);
            }
        }
    }

    // ---- registration ----

    /** Our datagrams leave from another port now: the exchange is told at once. */
    public void portChanged() {
        if (registration == Registration.DONE) registerAt = transport.now();
    }

    private void stopRegistration() {
        if (registrationLookup != null) resolver.cancel(registrationLookup);
        registrationLookup = null;
        register = null;
        registered = false;
        recordsWanted = false;
        confirmedForward = null;
        registration = Registration.OFF;
        cachedVerifier = null;
        cachedChallenge = null;
    }

    private void startRegistration() {
        registration = Registration.WAITING;
        registerAt = transport.now();
        tickRegistration();
    }

    private void registrationFailed(String reason) {
        register = null;
        registered = false;
        recordsWanted = false;
        registrationError = reason;
        registration = Registration.WAITING;
        registerAt = transport.now() + REGISTER_RETRY_TICKS;
    }

    private void tickRegistration() {
        if (registration == Registration.OFF) return;
        long now = transport.now();
        var address = transport.localAddress();
        if (registration == Registration.DONE && address != null && !address.equals(registeredFrom)) {
            registerAt = now; // our address changed: tell the exchange at once
        }
        switch (registration) {
            case WAITING, DONE -> {
                if (now < registerAt || address == null) return;
                registration = Registration.RESOLVING;
                var spec = config.exchange() != null ? config.exchange() : config.domain();
                var direct = PhoneNames.endpoint(spec);
                if (direct != null) {
                    sendRegister(direct);
                } else {
                    registrationLookup = resolver.find(spec, (found, error) -> {
                        registrationLookup = null;
                        if (found != null) sendRegister(found);
                        else registrationFailed(error);
                    });
                }
            }
            case SENT, ANSWERING -> {
                if (now >= register.deadline) registrationFailed("timeout");
                else if (due(register)) transport.send(register.address, register.port, register.data);
            }
            default -> {
            }
        }
    }

    private void sendRegister(PhoneNames.Identity to) {
        exchange = to;
        registrationCall = newId();
        registrationSeq = 1;
        registration = Registration.SENT;
        register(PhoneWire.encode("REGISTER", registrationCall, registrationSeq, "from", config.identity(),
                "to", config.domain() == null ? "" : config.domain(), "account", config.accountName(),
                "features", features(), "sim", sim.isEmpty() ? null : sim));
    }

    private void register(byte[] data) {
        register = new Repeat(registrationCall, registrationSeq, exchange.address(), exchange.port(), data,
                transport.now());
        var error = transport.send(exchange.address(), exchange.port(), data);
        if ("no_route".equals(error)) registrationFailed(error);
    }

    private void onRegistration(PhoneWire.Message message) {
        switch (message.method()) {
            case "CHALLENGE" -> {
                if (registration == Registration.SENT) answerChallenge(message);
            }
            case "OK" -> {
                long seconds = Math.clamp(message.number("expires", REGISTER_DEFAULT_SECONDS), 10, 3600);
                register = null;
                registered = true;
                registrationError = null;
                confirmedForward = forward(message.fields().get("features"));
                recordsWanted = Boolean.TRUE.equals(message.flag("records"));
                var signed = sim.isEmpty() ? null : message.text("pass", Signed.MAX_TOKEN);
                pass = signed == null ? "" : signed;
                registration = Registration.DONE;
                registeredFrom = transport.localAddress();
                registerAt = transport.now() + seconds * 10; // half the lifetime
            }
            case "ERROR" -> {
                var code = message.text("code", 32);
                pass = ""; // the exchange says no: what it signed before is not to be shown on
                registrationFailed(code != null && code.matches("[a-z_]+") ? code : "error");
            }
            default -> {
            }
        }
    }

    private void answerChallenge(PhoneWire.Message message) {
        var salt = message.text("salt", 128);
        var nonce = message.text("nonce", 128);
        var server = message.text("server", 128);
        long iterations = message.number("iterations", 0);
        var password = config.password();
        if (password == null) {
            registrationFailed("denied");
            return;
        }
        if (salt == null || !salt.matches("([0-9a-fA-F]{2})+") || nonce == null || nonce.isEmpty() || server == null
                || iterations < 1 || iterations > MAX_ITERATIONS) {
            registrationFailed("invalid");
            return;
        }
        var challenge = salt + " " + iterations;
        if (!challenge.equals(cachedChallenge)) {
            if (!transport.allowHash((int) iterations)) {
                registrationFailed("rate_limited");
                return;
            }
            cachedVerifier = Crypto.passwordHash(password, Crypto.fromHex(salt), (int) iterations);
            cachedChallenge = challenge;
        }
        Arrays.fill(password, (byte) 0);
        var account = config.accountName();
        var text = String.join("\n", "trunkline-auth-v1", "phone", server, account, nonce);
        var proof = Crypto.toHex(Crypto.hmacSha256(cachedVerifier, text.getBytes(StandardCharsets.US_ASCII)));
        registrationSeq++;
        registration = Registration.ANSWERING;
        // After a change of network the exchange drops the registration from the old address at once.
        var was = registeredFrom != null && !registeredFrom.equals(transport.localAddress())
                ? registeredFrom.toString() : null;
        register(PhoneWire.encode("REGISTER", registrationCall, registrationSeq, "from", config.identity(),
                "to", config.domain() == null ? "" : config.domain(), "account", account, "nonce", nonce,
                "proof", proof, "features", features(), "sim", sim.isEmpty() ? null : sim, "was", was));
    }

    /** Null (left out) for a phone which never asked for any; an empty object withdraws them. */
    private Map<String, Object> features() {
        if (!forwardAsked) return null;
        return forward == null ? Map.of() : Map.of("forward",
                Map.of("to", forward.to(), "when", forward.always() ? "always" : "fallback"));
    }

    private static Forward forward(Object features) {
        if (features instanceof Map<?, ?> map && map.get("forward") instanceof Map<?, ?> given
                && PhoneWire.printable(given.get("to"), MAX_NAME) instanceof String to && PhoneNames.parse(to) != null) {
            return new Forward(to, "always".equals(given.get("when")));
        }
        return null;
    }

    // ---- for the voice layer ----

    /** The media leg of the call in front, if it is ACTIVE; else null. */
    public Leg leg() {
        var front = front();
        return front == null || front.state != PhoneState.ACTIVE ? null : legOf(front);
    }

    /** Every ACTIVE call's media leg. */
    /** Marks or clears a call whose way has no room for it. */
    public void congested(String callId, boolean congested) {
        var call = byId(callId);
        if (call == null || call.congested == congested) return;
        call.congested = congested;
        publish();
    }

    /** A router would not carry what was sent there: the calls still being placed to it fail with that reason. */
    public void refused(Ip4 to, int port, String reason) {
        for (var call : List.copyOf(calls)) {
            if (calls.contains(call) && call.invite != null && !call.provisional && to.equals(call.invite.address)
                    && port == call.invite.port) {
                abandon(call);
                fail(call, reason);
                publish();
            }
        }
    }

    public List<Leg> legs() {
        return calls.stream().filter(c -> c.state == PhoneState.ACTIVE).map(this::legOf).toList();
    }

    private Leg legOf(Call c) {
        return new Leg(c.id, c.address, c.port, c.consent, muted(), c.held || c.heldByPeer, c.member,
                !c.member || c.readyAt >= 0 && transport.now() >= c.readyAt);
    }

    /**
     * {@code held}: by either side. {@code member}: a member of the conference this phone hosts.
     * {@code ready}: false while a member is still being announced. Only an unheld, ready leg may carry audio.
     */
    public record Leg(String callId, Ip4 peerAddress, int peerPort, boolean consented, boolean muted, boolean held,
            boolean member, boolean ready) {
    }
}
