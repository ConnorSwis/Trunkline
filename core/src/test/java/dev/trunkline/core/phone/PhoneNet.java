package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * A simulated datagram network for the phone state machine: seeded loss, duplication and delay (which
 * reorders), phones, a scripted exchange and a scripted DNS server.
 */
final class PhoneNet {
    interface Server {
        void receive(Ip4 from, int fromPort, Map<?, ?> message);
    }

    private record Datagram(long at, long order, Ip4 from, int fromPort, Ip4 to, int toPort, byte[] data) {
    }

    /** One message as put on the wire, lost or not. */
    record Sent(long at, Ip4 from, Ip4 to, String method, String text) {
    }

    private final PriorityQueue<Datagram> queue = new PriorityQueue<>((a, b) ->
            a.at != b.at ? Long.compare(a.at, b.at) : Long.compare(a.order, b.order));
    final Map<Ip4, Phone> phones = new LinkedHashMap<>();
    private final Map<Ip4, Server> servers = new HashMap<>();
    final List<Sent> log = new ArrayList<>();
    final Random random;
    double loss;
    double duplicate;
    int jitter;
    long now;
    private long order;

    PhoneNet(long seed) {
        random = new Random(seed);
    }

    void send(Ip4 from, int fromPort, Ip4 to, int toPort, byte[] data) {
        var text = new String(data, StandardCharsets.UTF_8);
        var map = text.startsWith("{") ? text : "";
        var method = "";
        int m = map.indexOf("\"m\":\"");
        if (m >= 0) method = map.substring(m + 5, map.indexOf('"', m + 5));
        log.add(new Sent(now, from, to, method, text));
        if (random.nextDouble() < loss) return;
        int copies = random.nextDouble() < duplicate ? 2 : 1;
        for (int i = 0; i < copies; i++) {
            long delay = 1 + (jitter > 0 ? random.nextInt(jitter + 1) : 0);
            queue.add(new Datagram(now + delay, order++, from, fromPort, to, toPort, data.clone()));
        }
    }

    void tick(int count) {
        for (int i = 0; i < count; i++) {
            now++;
            while (!queue.isEmpty() && queue.peek().at <= now) {
                var next = queue.poll();
                var phone = phones.get(next.to);
                if (phone != null && !phone.cut) {
                    if (next.toPort == 5060) phone.endpoint.receive(next.from, next.fromPort, next.data);
                    else phone.endpoint.receiveDns(next.from, next.fromPort, next.data);
                }
                var server = servers.get(next.to);
                if (server != null) {
                    server.receive(next.from, next.fromPort, (Map<?, ?>) Json.parse(next.data, 8192));
                }
            }
            for (var phone : phones.values()) phone.endpoint.tick();
        }
    }

    /** A scripted server at an address. */
    void serve(Ip4 address, Server server) {
        servers.put(address, server);
    }

    Phone phone(String address) {
        return new Phone(Ip4.parse(address));
    }

    final class Phone implements PhoneTransport {
        Ip4 address;
        final PhoneEndpoint endpoint;
        final List<PhoneStatus> history = new ArrayList<>();
        final List<Ip4> dns = new ArrayList<>();
        /** Cut off from the network: it neither sends nor receives. */
        boolean cut;
        int hashes;
        boolean accepts = true;
        CallFilter screen = (kind, from, verified) -> true;
        final List<PhoneMessage> messages = new ArrayList<>();
        final List<PhoneReply> replies = new ArrayList<>();

        final List<CallOffer> offers = new ArrayList<>();
        final List<String> announced = new ArrayList<>();
        final List<String> faxes = new ArrayList<>();

        @Override
        public void offer(CallOffer offer) {
            offers.add(offer);
        }

        @Override
        public void members(String callId, List<CallInfo.Member> members, String announce) {
            announced.add(announce);
        }

        @Override
        public void fax(Ip4 from, int port, byte[] data) {
            faxes.add(new String(data, StandardCharsets.UTF_8));
        }

        @Override
        public boolean accepts(CallFilter.Kind kind, String from, boolean verified) {
            return screen.accepts(kind, from, verified);
        }

        @Override
        public boolean acceptsMessages() {
            return accepts;
        }

        @Override
        public void message(PhoneMessage message) {
            messages.add(message);
        }

        @Override
        public void reply(PhoneReply reply) {
            replies.add(reply);
        }

        private Phone(Ip4 address) {
            this.address = address;
            this.endpoint = new PhoneEndpoint(this);
            phones.put(address, this);
        }

        @Override
        public long now() {
            return PhoneNet.this.now;
        }

        @Override
        public Random random() {
            return random;
        }

        @Override
        public String send(Ip4 to, int port, byte[] data) {
            if (cut) return "link_down";
            PhoneNet.this.send(address, 5060, to, port, data);
            return null;
        }

        @Override
        public void sendDns(Ip4 server, byte[] data) {
            if (!cut) PhoneNet.this.send(address, 50000, server, 53, data);
        }

        /** The phone is on another network from now on. */
        void move(String to) {
            phones.remove(address);
            address = Ip4.parse(to);
            phones.put(address, this);
        }

        @Override
        public Ip4 localAddress() {
            return address;
        }

        @Override
        public List<Ip4> dnsServers() {
            return dns;
        }

        @Override
        public boolean allowHash(int iterations) {
            hashes++;
            return true;
        }

        @Override
        public void changed(PhoneStatus status) {
            history.add(status);
        }

        PhoneState state() {
            return endpoint.status().state();
        }

        String reason() {
            return endpoint.status().reason();
        }

        String dial(String target) {
            return endpoint.dial(target, true);
        }

        String dialIp(Phone other) {
            return dial("ip:" + other.address);
        }

        boolean answer() {
            return endpoint.answer(endpoint.status().callId());
        }

        /** Every state this phone went through, without repeats. */
        List<PhoneState> states() {
            var out = new ArrayList<PhoneState>();
            for (var status : history) {
                if (out.isEmpty() || out.getLast() != status.state()) out.add(status.state());
            }
            return out;
        }
    }

    /** An exchange as pbxd would be written from docs/contracts: challenge login and redirects. */
    final class Exchange implements Server {
        final Ip4 address;
        final Map<String, String> passwords = new HashMap<>();
        final Map<String, String> registered = new HashMap<>();
        /** Fixed answers: number to redirect targets (hunt lists, trunks). */
        final Map<String, List<String>> redirects = new HashMap<>();
        private final Map<String, String> nonces = new HashMap<>();
        int ringSeconds;
        boolean open;
        /** Ask phones for call records, and sign a SIM pass for those which name a SIM. */
        boolean records;
        boolean refuseRecords;
        String pass;
        final List<Map<?, ?>> callRecords = new ArrayList<>();
        final List<Map<?, ?>> registers = new ArrayList<>();

        Exchange(String address) {
            this.address = Ip4.parse(address);
            servers.put(this.address, this);
        }

        private void reply(Ip4 to, int port, Map<?, ?> request, String method, Object... extra) {
            var out = new LinkedHashMap<String, Object>();
            out.put("v", 1L);
            out.put("m", method);
            out.put("call", request.get("call"));
            out.put("seq", request.get("seq"));
            out.put("re", request.get("m"));
            for (int i = 0; i + 1 < extra.length; i += 2) out.put((String) extra[i], extra[i + 1]);
            PhoneNet.this.send(address, 5060, to, port, Json.writeBytes(out));
        }

        @Override
        public void receive(Ip4 from, int fromPort, Map<?, ?> message) {
            switch ((String) message.get("m")) {
                case "REGISTER" -> register(from, fromPort, message);
                case "INVITE" -> invite(from, fromPort, message);
                case "CDR" -> {
                    callRecords.add(message);
                    if (refuseRecords) reply(from, fromPort, message, "ERROR", "code", "not_found");
                    else reply(from, fromPort, message, "OK");
                }
                default -> {
                }
            }
        }

        private void register(Ip4 from, int fromPort, Map<?, ?> message) {
            registers.add(message);
            var account = (String) message.get("account");
            var number = ((String) message.get("from")).split("@")[0];
            if (!open) {
                if (!passwords.containsKey(account)) {
                    reply(from, fromPort, message, "ERROR", "code", "denied");
                    return;
                }
                var salt = "00112233445566778899aabbccddeeff";
                if (message.get("proof") == null) {
                    var nonce = nonces.computeIfAbsent((String) message.get("call"), c -> "nonce-" + c.substring(0, 8));
                    reply(from, fromPort, message, "CHALLENGE", "salt", salt, "iterations", 1000, "nonce", nonce,
                            "server", "pbx.craft");
                    return;
                }
                var verifier = Crypto.passwordHash(passwords.get(account).getBytes(StandardCharsets.UTF_8),
                        Crypto.fromHex(salt), 1000);
                var text = "trunkline-auth-v1\nphone\npbx.craft\n" + account + "\n" + nonces.get((String) message.get("call"));
                var expected = Crypto.toHex(Crypto.hmacSha256(verifier, text.getBytes(StandardCharsets.UTF_8)));
                if (!expected.equals(message.get("proof"))) {
                    reply(from, fromPort, message, "ERROR", "code", "denied");
                    return;
                }
            }
            registered.put(number, "ip:" + from);
            var extra = new ArrayList<Object>(List.of("expires", 120));
            if (records) extra.addAll(List.of("records", true));
            if (pass != null && message.get("sim") != null) extra.addAll(List.of("pass", pass));
            reply(from, fromPort, message, "OK", extra.toArray());
        }

        private void invite(Ip4 from, int fromPort, Map<?, ?> message) {
            var number = ((String) message.get("to")).split("@")[0];
            var targets = redirects.get(number);
            if (targets == null && registered.containsKey(number)) targets = List.of(registered.get(number));
            if (targets == null) {
                reply(from, fromPort, message, "ERROR", "code", "not_found");
            } else if (ringSeconds > 0) {
                reply(from, fromPort, message, "REDIRECT", "targets", targets, "ringSeconds", ringSeconds);
            } else {
                reply(from, fromPort, message, "REDIRECT", "targets", targets);
            }
        }
    }

    /** A DNS server with one SRV record per name, as the registry answers it. */
    final class Dns implements Server {
        final Ip4 address;
        final Map<String, Ip4> exchanges = new HashMap<>();

        Dns(String address) {
            this.address = Ip4.parse(address);
            servers.put(this.address, this);
        }

        @Override
        public void receive(Ip4 from, int fromPort, Map<?, ?> query) {
            var name = (String) query.get("q");
            var type = (String) query.get("t");
            var answers = new ArrayList<Object>();
            var additional = new ArrayList<Object>();
            var domain = name.startsWith("_phone._datagram.") ? name.substring("_phone._datagram.".length()) : null;
            if (type.equals("SRV") && domain != null && exchanges.containsKey(domain)) {
                answers.add(Map.of("n", name, "t", "SRV", "ttl", 60, "p", 0, "w", 0, "port", 5060, "d", "pbx." + domain));
                additional.add(Map.of("n", "pbx." + domain, "t", "A", "ttl", 60, "a", exchanges.get(domain).toString()));
            }
            PhoneNet.this.send(address, 53, from, fromPort, Json.writeBytes(Map.of("v", 1, "id", query.get("id"), "q",
                    name, "t", type, "rc", answers.isEmpty() ? "nxdomain" : "ok", "an", answers, "ns", List.of(), "ar",
                    additional)));
        }
    }
}
