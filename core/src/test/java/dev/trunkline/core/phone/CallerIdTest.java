package dev.trunkline.core.phone;

import static dev.trunkline.core.phone.PhoneState.IDLE;
import static dev.trunkline.core.phone.PhoneState.RINGING_IN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.secure.Signed;
import dev.trunkline.core.secure.SiteCert;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/** Caller identity (commerce.md 7): who is verified, and everyone who must not be. */
class CallerIdTest {
    private final PhoneNet net = new PhoneNet(11);

    /** A domain with its owner key and a certificate for its exchange. */
    private static final class Domain {
        final String name;
        final Crypto.KeyPair owner = Crypto.ed25519KeyPair();
        final Crypto.KeyPair site = Crypto.ed25519KeyPair();
        final byte[] cert;

        Domain(String name) {
            this.name = name;
            long now = System.currentTimeMillis();
            cert = SiteCert.issue(owner.privateSeed(), site.publicKey(), name, now - 3_600_000, now + 86_400_000L * 20);
        }

        String sign(String purpose, Map<String, Object> payload, long signedAt, long life) {
            return Signed.sign(site.privateSeed(), cert, purpose, payload, signedAt, life);
        }
    }

    private final Domain acme = new Domain("acme.craft");
    private final Domain evil = new Domain("evil.craft");
    private final Map<String, Domain> registry = new LinkedHashMap<>();
    private int lookups;

    private void registry(Domain... domains) {
        for (var domain : domains) registry.put(domain.name, domain);
        net.serve(Ip4.REGISTRY, (from, port, message) -> {
            if (!"KEY".equals(message.get("t"))) return; // a phone with a domain also looks its exchange up
            lookups++;
            var domain = registry.get(message.get("q"));
            var answers = domain == null ? List.of()
                    : List.of(Map.of("n", domain.name, "t", "KEY", "key", Crypto.toHex(domain.owner.publicKey())));
            net.send(Ip4.REGISTRY, 53, from, port, Json.writeBytes(Map.of("v", 1L, "id", message.get("id"),
                    "q", message.get("q"), "t", "KEY", "rc", domain == null ? "nxdomain" : "ok", "an", answers)));
        });
    }

    private void until(BooleanSupplier condition, int ticks, String what) {
        for (int i = 0; i < ticks && !condition.getAsBoolean(); i++) net.tick(1);
        assertTrue(condition.getAsBoolean(), what);
    }

    private static Map<String, Object> callToken(String call, String from, Ip4 ip) {
        var out = new LinkedHashMap<String, Object>();
        out.put("call", call);
        out.put("from", from);
        out.put("ip", ip.toString());
        out.put("to", "201");
        return out;
    }

    private void invite(Ip4 from, Ip4 to, String call, String claimed, String token) {
        var out = new LinkedHashMap<String, Object>(Map.of("v", 1L, "m", "INVITE", "call", call, "seq", 1L,
                "from", claimed, "to", "201"));
        if (token != null) out.put("id", token);
        net.send(from, 5060, to, 5060, Json.writeBytes(out));
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private final Ip4 caller = Ip4.parse("10.0.0.5");
    private final Ip4 impostor = Ip4.parse("10.0.0.66");

    private PhoneStatus ringWith(PhoneNet.Phone phone, Ip4 from, String call, String claimed, String token) {
        invite(from, phone.address, call, claimed, token);
        until(() -> phone.state() == RINGING_IN, 60, "rings");
        var status = phone.endpoint.status();
        phone.endpoint.hangup();
        net.tick(110);
        assertEquals(IDLE, phone.state());
        return status;
    }

    private PhoneNet.Phone fresh(int n) {
        return net.phone("10.0.1." + n);
    }

    private String good(String call) {
        return acme.sign("call", callToken(call, "200@acme.craft", caller), System.currentTimeMillis(), 60_000);
    }

    @Test
    void onlyAMatchingTokenOfTheCallersOwnDomainVerifies() {
        registry(acme, evil);
        var call = id();
        var status = ringWith(fresh(1), caller, call, "200@acme.craft", good(call));
        assertTrue(status.verified(), "a signed caller");
        assertEquals("200@acme.craft", status.peer());

        // No token at all: rings at once, unverified, and nobody asks the registry.
        int before = lookups;
        assertFalse(ringWith(fresh(2), impostor, id(), "200@acme.craft", null).verified());
        assertEquals(before, lookups);

        // The impostor copies number, name and even the token: the address gives it away.
        call = id();
        assertFalse(ringWith(fresh(3), impostor, call, "200@acme.craft", good(call)).verified(), "stolen token");
        // Replayed for another call.
        assertFalse(ringWith(fresh(4), caller, id(), "200@acme.craft", good(id())).verified(), "replayed");
        // Another name in front of the same token.
        call = id();
        assertFalse(ringWith(fresh(5), caller, call, "201@acme.craft", good(call)).verified(), "other number");
        // Expired.
        call = id();
        var old = acme.sign("call", callToken(call, "200@acme.craft", caller), System.currentTimeMillis() - 120_000,
                60_000);
        assertFalse(ringWith(fresh(6), caller, call, "200@acme.craft", old).verified(), "expired");
        // Signed for another purpose.
        call = id();
        var text = acme.sign("text", callToken(call, "200@acme.craft", caller), System.currentTimeMillis(), 60_000);
        assertFalse(ringWith(fresh(7), caller, call, "200@acme.craft", text).verified(), "wrong purpose");
        // Another domain's certificate speaking for acme.
        call = id();
        var forged = evil.sign("call", callToken(call, "200@acme.craft", caller), System.currentTimeMillis(), 60_000);
        assertFalse(ringWith(fresh(8), caller, call, "200@acme.craft", forged).verified(), "other issuer");
        // Somebody who calls itself acme with a key the registry does not know.
        var fake = new Domain("acme.craft");
        call = id();
        var other = fake.sign("call", callToken(call, "200@acme.craft", caller), System.currentTimeMillis(), 60_000);
        assertFalse(ringWith(fresh(9), caller, call, "200@acme.craft", other).verified(), "unknown key");
    }

    @Test
    void aSilentRegistryMeansUnverifiedAfterTwoSeconds() {
        var phone = fresh(1);
        var call = id();
        invite(caller, phone.address, call, "200@acme.craft", good(call));
        net.tick(30);
        assertEquals(IDLE, phone.state(), "nothing is shown while the key is looked up");
        until(() -> phone.state() == RINGING_IN, 20, "rings anyway");
        assertFalse(phone.endpoint.status().verified());
    }

    @Test
    void aCallCancelledWhileItIsCheckedNeverRings() {
        var phone = fresh(1);
        var call = id();
        invite(caller, phone.address, call, "200@acme.craft", good(call));
        net.tick(3);
        net.send(caller, 5060, phone.address, 5060, Json.writeBytes(Map.of("v", 1L, "m", "CANCEL", "call", call,
                "seq", 2L)));
        net.tick(60);
        assertEquals(IDLE, phone.state());
        assertTrue(phone.history.stream().noneMatch(s -> s.state() == RINGING_IN));
    }

    @Test
    void theCallerCarriesWhatItsExchangeSignedEvenToAnotherDomain() {
        registry(acme);
        var alice = net.phone("10.0.0.5");
        var bob = net.phone("10.0.2.9");
        var home = Ip4.parse("10.0.0.20");
        var seen = new ArrayList<String>();
        net.serve(home, (from, port, message) -> {
            var method = message.get("m");
            var reply = new LinkedHashMap<String, Object>(Map.of("v", 1L, "call", message.get("call"),
                    "seq", message.get("seq"), "re", method));
            if (method.equals("REGISTER")) {
                reply.put("m", "OK");
                reply.put("expires", 120L);
            } else if (method.equals("INVITE")) {
                seen.add((String) message.get("to"));
                reply.put("m", "REDIRECT");
                reply.put("targets", List.of("ip:" + bob.address));
                reply.put("id", acme.sign("call", callToken((String) message.get("call"), "200@acme.craft", from),
                        System.currentTimeMillis(), 60_000));
            } else {
                return;
            }
            net.send(home, 5060, from, port, Json.writeBytes(reply));
        });
        alice.endpoint.configure(new PhoneConfig("200", "acme.craft", "10.0.0.20", null, null));
        net.tick(20);
        assertTrue(alice.endpoint.status().registered());
        alice.dial("300@other.craft");
        until(() -> bob.state() == RINGING_IN, 100, "rings");
        assertEquals(List.of("300@other.craft"), seen, "our own exchange is asked first");
        assertTrue(bob.endpoint.status().verified());
        assertEquals("200@acme.craft", bob.endpoint.status().peer());
    }

    /** An exchange which sends 200@acme.craft on to bob, with a limit in its reply, its claim, both or neither. */
    private void limited(PhoneNet.Phone alice, PhoneNet.Phone bob, Long inReply, Long inClaim) {
        var home = Ip4.parse("10.0.0.20");
        net.serve(home, (from, port, message) -> {
            var method = message.get("m");
            var reply = new LinkedHashMap<String, Object>(Map.of("v", 1L, "call", message.get("call"),
                    "seq", message.get("seq"), "re", method));
            if (method.equals("REGISTER")) {
                reply.put("m", "OK");
                reply.put("expires", 120L);
            } else if (method.equals("INVITE")) {
                reply.put("m", "REDIRECT");
                reply.put("targets", List.of("ip:" + bob.address));
                if (inReply != null) reply.put("maxSeconds", inReply);
                var claim = callToken((String) message.get("call"), "200@acme.craft", from);
                if (inClaim != null) claim.put("maxSeconds", inClaim);
                reply.put("id", acme.sign("call", claim, System.currentTimeMillis(), 60_000));
            } else {
                return;
            }
            net.send(home, 5060, from, port, Json.writeBytes(reply));
        });
        alice.endpoint.configure(new PhoneConfig("200", "acme.craft", "10.0.0.20", null, null));
        net.tick(20);
        alice.dial("201");
        until(() -> bob.state() == RINGING_IN, 100, "rings");
        assertTrue(bob.endpoint.answer(bob.endpoint.status().callId()));
        net.tick(20);
        assertEquals(PhoneState.ACTIVE, alice.state());
        assertEquals(PhoneState.ACTIVE, bob.state());
    }

    private void endsAfterTenSeconds(Long inReply, Long inClaim, boolean callerHangsUp) {
        registry(acme);
        var alice = net.phone("10.0.0.5");
        var bob = net.phone("10.0.2.9");
        limited(alice, bob, inReply, inClaim);
        net.tick(160);
        assertEquals(PhoneState.ACTIVE, alice.state(), "not yet");
        net.tick(40);
        var cutting = callerHangsUp ? alice : bob;
        var other = callerHangsUp ? bob : alice;
        assertEquals("time_limit", cutting.endpoint.status().reason());
        assertEquals("hangup", other.endpoint.status().reason());
    }

    @Test
    void theCallerHangsUpWhenTheTimeInItsExchangesReplyIsUp() {
        endsAfterTenSeconds(10L, null, true);
    }

    @Test
    void theCalleeHangsUpWhenTheTimeInTheVerifiedClaimIsUp() {
        endsAfterTenSeconds(null, 10L, false);
    }

    @Test
    void withoutALimitTheCallGoesOn() {
        registry(acme);
        var alice = net.phone("10.0.0.5");
        var bob = net.phone("10.0.2.9");
        limited(alice, bob, 0L, -5L);
        net.tick(400);
        assertEquals(PhoneState.ACTIVE, alice.state());
        assertEquals(PhoneState.ACTIVE, bob.state());
    }

    @Test
    void aRefusalByOurOwnExchangeIsNotRoutedAround() {
        var alice = net.phone("10.0.0.5");
        var home = Ip4.parse("10.0.0.20");
        var seen = new ArrayList<String>();
        net.serve(home, (from, port, message) -> {
            var method = message.get("m");
            var reply = new LinkedHashMap<String, Object>(Map.of("v", 1L, "call", message.get("call"),
                    "seq", message.get("seq"), "re", method));
            if (method.equals("REGISTER")) {
                reply.put("m", "OK");
                reply.put("expires", 120L);
            } else if (method.equals("INVITE")) {
                seen.add((String) message.get("to"));
                reply.put("m", "ERROR");
                reply.put("code", "denied");
            } else {
                return;
            }
            net.send(home, 5060, from, port, Json.writeBytes(reply));
        });
        alice.endpoint.configure(new PhoneConfig("200", "acme.craft", "10.0.0.20", null, null));
        net.tick(20);
        alice.dial("300@other.craft");
        net.tick(60);
        assertEquals("denied", alice.endpoint.status().reason());
        assertEquals(List.of("300@other.craft"), seen);
    }

    private void text(PhoneNet.Phone to, String id, String body, String token) {
        var out = new LinkedHashMap<String, Object>(Map.of("v", 1L, "m", "MESSAGE", "call", id, "seq", 1L,
                "id", id, "from", "200@acme.craft", "to", "201@other.craft", "text", body));
        out.put("signed", token);
        net.send(Ip4.parse("10.0.0.20"), 5060, to.address, 5060, Json.writeBytes(out));
    }

    private String textToken(String id, String body, String to, long life, long signedAt) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("id", id);
        payload.put("from", "200@acme.craft");
        payload.put("to", to);
        payload.put("hash", Crypto.toHex(Crypto.sha256(body.getBytes(StandardCharsets.UTF_8))));
        return acme.sign("text", payload, signedAt, life);
    }

    @Test
    void textsAreVerifiedOnlyForExactlyWhatWasSigned() {
        registry(acme);
        var phone = fresh(1);
        phone.endpoint.configure(new PhoneConfig("201", "other.craft", null, null, null));
        long now = System.currentTimeMillis();
        var a = id();
        var b = id();
        var c = id();
        var d = id();
        text(phone, a, "héllo", textToken(a, "héllo", "201@other.craft", 100_000, now));
        text(phone, b, "send diamonds", textToken(b, "hello", "201@other.craft", 100_000, now));
        text(phone, c, "for you", textToken(c, "for you", "999@other.craft", 100_000, now));
        text(phone, d, "late", textToken(d, "late", "201@other.craft", 1000, now - 5000));
        net.tick(40);
        assertEquals(4, phone.messages.size());
        for (var message : phone.messages) {
            assertEquals(message.id().equals(a), message.verified(), message.text());
        }
    }
}
