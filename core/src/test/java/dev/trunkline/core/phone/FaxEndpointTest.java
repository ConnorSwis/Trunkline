package dev.trunkline.core.phone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.fax.FaxInbox;
import dev.trunkline.core.fax.FaxResult;
import dev.trunkline.core.fax.ReceivedFax;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.secure.Signed;
import dev.trunkline.core.secure.SiteCert;
import dev.trunkline.core.security.Crypto;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Faxes between two machines through a scripted exchange, on a tiny in-memory network. */
class FaxEndpointTest {
    private static final Ip4 EXCHANGE = Ip4.parse("10.0.9.9");

    private final List<Runnable> wire = new ArrayList<>();
    private final Map<Ip4, Machine> machines = new LinkedHashMap<>();
    private final Random random = new Random(5);
    private long now;
    /** Datagrams still to be lost. */
    private int lose;
    /** Without a certificate the exchange signs nothing. */
    private boolean certificate = true;
    /** Changes what a page stream carries. */
    private boolean tamper;

    private final Crypto.KeyPair owner = Crypto.ed25519KeyPair();
    private final Crypto.KeyPair site = Crypto.ed25519KeyPair();
    private final byte[] cert = SiteCert.issue(owner.privateSeed(), site.publicKey(), "acme.craft",
            System.currentTimeMillis() - 3_600_000, System.currentTimeMillis() + 86_400_000L * 20);

    private static final class Pipe implements FaxTransport.Stream {
        final Ip4 peer;
        final ByteArrayOutputStream in = new ByteArrayOutputStream();
        Pipe other;
        boolean closed;
        java.util.function.UnaryOperator<byte[]> change = b -> b;

        Pipe(Ip4 peer) {
            this.peer = peer;
        }

        @Override
        public Ip4 peer() {
            return peer;
        }

        @Override
        public int send(byte[] data, int offset) {
            if (closed) throw new NetException("closed", "closed");
            int length = Math.min(1000, data.length - offset);
            other.in.writeBytes(change.apply(java.util.Arrays.copyOfRange(data, offset, offset + length)));
            return length;
        }

        @Override
        public byte[] receive() {
            if (in.size() > 0) {
                var out = in.toByteArray();
                in.reset();
                return out;
            }
            if (other.closed) throw new NetException("closed", "closed");
            return null;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private final class Machine implements FaxTransport, FaxInbox {
        final Ip4 address;
        final String number;
        final FaxEndpoint endpoint;
        final ArrayDeque<Pipe> waiting = new ArrayDeque<>();
        final List<ReceivedFax> stored = new ArrayList<>();
        final List<FaxResult> results = new ArrayList<>();
        String refusal;

        Machine(String address, String number) {
            this.address = Ip4.parse(address);
            this.number = number;
            machines.put(this.address, this);
            endpoint = new FaxEndpoint(this);
            endpoint.receiveInto(this);
        }

        @Override public long now() { return now; }
        @Override public Random random() { return random; }
        @Override public Ip4 localAddress() { return address; }
        @Override public List<Ip4> dnsServers() { return List.of(); }
        @Override public PhoneConfig config() {
            return new PhoneConfig(number, "acme.craft", EXCHANGE.toString(), null, null);
        }
        @Override public boolean registered() { return true; }

        @Override
        public String send(Ip4 to, int port, byte[] data) {
            if (lose > 0) {
                lose--;
                return null;
            }
            var from = address;
            wire.add(() -> {
                if (to.equals(EXCHANGE)) exchange(this, (Map<?, ?>) Json.parse(data, 8192));
                else if (machines.containsKey(to)) machines.get(to).endpoint.receive(from, 5060, data);
            });
            return null;
        }

        @Override
        public void sendDns(Ip4 server, byte[] data) {
            var query = (Map<?, ?>) Json.parse(data, 8192);
            wire.add(() -> endpoint.receiveDns(Ip4.REGISTRY, 53, Json.writeBytes(Map.of("v", 1L, "id", query.get("id"),
                    "q", query.get("q"), "t", "KEY", "rc", "ok", "an",
                    List.of(Map.of("key", Crypto.toHex(owner.publicKey())))))));
        }

        @Override public boolean listen() { return true; }
        @Override public Stream accept() { return waiting.poll(); }

        @Override
        public Stream connect(Ip4 to, int port) {
            assertEquals(FaxTransport.PORT, port);
            var mine = new Pipe(to);
            var theirs = new Pipe(address);
            mine.other = theirs;
            theirs.other = mine;
            if (tamper) mine.change = b -> new String(b, StandardCharsets.UTF_8).replace("Dear", "Deer")
                    .getBytes(StandardCharsets.UTF_8);
            machines.get(to).waiting.add(theirs);
            return mine;
        }

        @Override public String admit(String from, boolean verified) { return refusal; }
        @Override public String stored(String from, String id) {
            return stored.stream().filter(f -> f.id().equals(id) && f.from().equals(from))
                    .map(f -> f.document().hash()).findFirst().orElse(null);
        }
        @Override public boolean store(ReceivedFax fax) { return stored.add(fax); }

        FaxResult send(String target, FaxDocument document) {
            int before = results.size();
            endpoint.send(UUID.randomUUID().toString(), target, document, 1000, results::add);
            run(1400, () -> results.size() > before);
            assertEquals(before + 1, results.size(), "one outcome");
            return results.getLast();
        }
    }

    private final Machine alice = new Machine("10.0.1.1", "201");
    private final Machine bob = new Machine("10.0.1.2", "202");

    private void exchange(FaxTransport from, Map<?, ?> message) {
        var sender = (Machine) from;
        var method = (String) message.get("m");
        var reply = new LinkedHashMap<String, Object>(Map.of("v", 1L, "call", message.get("call"),
                "seq", message.get("seq"), "re", method));
        var payload = new LinkedHashMap<String, Object>();
        for (var key : List.of("id", "from", "to", "hash")) payload.put(key, message.get(key));
        if (method.equals("FAX")) {
            reply.put("m", "REDIRECT");
            var target = ((String) message.get("to")).split("@")[0];
            reply.put("targets", machines.values().stream().filter(m -> m.number.equals(target))
                    .map(m -> "ip:" + m.address).toList());
            if (certificate) reply.put("id-token", sign("fax", payload));
        } else {
            reply.put("m", "OK");
            payload.put("at", message.get("at"));
            if (certificate) reply.put("receipt", sign("fax-receipt", payload));
        }
        var data = Json.writeBytes(reply);
        wire.add(() -> sender.endpoint.receive(EXCHANGE, 5060, data));
    }

    private String sign(String purpose, Map<String, Object> payload) {
        return Signed.sign(site.privateSeed(), cert, purpose, payload, System.currentTimeMillis(), 60_000);
    }

    private void run(int ticks, java.util.function.BooleanSupplier done) {
        for (int i = 0; i < ticks && !done.getAsBoolean(); i++) {
            now++;
            var due = new ArrayList<>(wire);
            wire.clear();
            due.forEach(Runnable::run);
            machines.values().forEach(m -> m.endpoint.tick());
        }
    }

    private static final FaxDocument LETTER = new FaxDocument("Order", List.of("Dear Bob,\ntwo crates.", "Alice"));

    @Test
    void anIdAlreadyStoredCannotReceiptAnotherDocument() {
        var id = UUID.randomUUID().toString();
        alice.endpoint.send(id, "202", new FaxDocument("Note", List.of("harmless")), 1000, alice.results::add);
        run(1400, () -> alice.results.size() == 1);
        assertTrue(alice.results.getLast().ok());
        alice.endpoint.send(id, "202", new FaxDocument("Contract", List.of("I owe you")), 1000, alice.results::add);
        run(1400, () -> alice.results.size() == 2);
        assertEquals("invalid", alice.results.getLast().error());
        assertFalse(alice.results.getLast().receipt());
        assertEquals(1, bob.stored.size());
    }

    @Test
    void arrivesWholeWithProofOfSenderAndDelivery() {
        lose = 1; // the first request is repeated
        var result = alice.send("202", LETTER);
        assertTrue(result.ok(), result.toString());
        assertTrue(result.receipt());
        var fax = bob.stored.getFirst();
        assertEquals("201@acme.craft", fax.from());
        assertEquals(LETTER, fax.document());
        assertTrue(fax.verified());
    }

    @Test
    void theSignedReceiptIsHandedToTheSender() {
        var result = alice.send("202", LETTER);
        assertTrue(result.receipt());
        assertTrue(result.token() != null && !result.token().isEmpty());
        certificate = false;
        var unsigned = alice.send("202", new FaxDocument("Two", List.of("again")));
        assertTrue(unsigned.ok());
        assertTrue(unsigned.token() == null);
    }

    @Test
    void aMachineWhichSatIdleStillTakesAFax() {
        run(5000, () -> false);
        assertTrue(alice.send("202", LETTER).ok());
        run(5000, () -> false);
        assertTrue(alice.send("202", new FaxDocument("Later", List.of("still here"))).ok());
        assertEquals(2, bob.stored.size());
    }

    @Test
    void withoutACertificateNothingIsProved() {
        certificate = false;
        var result = alice.send("202", LETTER);
        assertTrue(result.ok());
        assertFalse(result.receipt());
        assertFalse(bob.stored.getFirst().verified());
    }

    @Test
    void refusalsAndDamageStoreNothing() {
        bob.refusal = "blocked";
        assertEquals("blocked", alice.send("202", LETTER).error());
        bob.refusal = "full";
        assertEquals("full", alice.send("202", LETTER).error());
        bob.refusal = null;
        bob.endpoint.receiveInto(null);
        assertEquals("no_fax", alice.send("202", LETTER).error());
        bob.endpoint.receiveInto(bob);
        tamper = true;
        assertEquals("damaged", alice.send("202", LETTER).error());
        assertTrue(bob.stored.isEmpty());
    }

    @Test
    void oneAddressGetsAsManyAMinuteAsItMaySend() {
        for (int i = 0; i < 6; i++) assertTrue(alice.send("202", LETTER).ok());
        assertEquals("busy", alice.send("202", LETTER).error());
        now += 1200;
        assertTrue(alice.send("202", LETTER).ok());
        assertEquals(7, bob.stored.size());
    }

    @Test
    void onlyBoundedCleanTextIsADocument() {
        assertTrue(LETTER.valid());
        assertFalse(new FaxDocument("x", List.of()).valid());
        assertFalse(new FaxDocument("x", java.util.Collections.nCopies(17, "a")).valid());
        assertFalse(new FaxDocument("x", List.of("a".repeat(8193))).valid());
        assertFalse(new FaxDocument("x", List.of("a\u0007")).valid());
        assertEquals("cred", FaxDocument.clean("\u00a7c\rred").substring(0));
        assertFalse(new FaxDocument("x", List.of("ab", "c")).hash().equals(new FaxDocument("x", List.of("a", "bc")).hash()));
    }
}
