package dev.trunkline.core.phone;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Text messages and sign-up of the phone state machine, over a lossy network and with hostile input. */
class PhoneMessageTest {
    private static String id(int n) {
        return new UUID(7, n).toString();
    }

    @Test
    void everyMessageArrivesExactlyOnceDespiteLossDuplicationAndReordering() {
        var net = new PhoneNet(11);
        var alice = net.phone("10.0.0.1");
        var bob = net.phone("10.0.0.2");
        net.loss = 0.3;
        net.duplicate = 0.3;
        net.jitter = 15;
        var texts = new ArrayList<String>();
        for (int i = 0; i < 12; i++) {
            texts.add("message " + i + " \u00e9\u4e2d \ud83d\ude00\nsecond line");
            alice.endpoint.sendMessage(id(i), "ip:10.0.0.2", texts.getLast(), 100 + i);
        }
        net.tick(400);
        assertEquals(12, alice.replies.size());
        assertTrue(alice.replies.stream().allMatch(r -> r.ok() && r.state().equals("delivered")),
                alice.replies.toString());
        assertEquals(12, bob.messages.size(), "no copy and nothing lost");
        assertEquals(texts.stream().sorted().toList(), bob.messages.stream().map(PhoneMessage::text).sorted().toList());
        assertEquals(Ip4.parse("10.0.0.1"), bob.messages.getFirst().source());
        assertFalse(bob.messages.getFirst().fromExchange());
        // Sending the same id again is answered, not delivered again.
        net.loss = net.duplicate = 0;
        alice.endpoint.sendMessage(id(0), "ip:10.0.0.2", texts.getFirst(), 100);
        net.tick(40);
        assertEquals(13, alice.replies.size());
        assertEquals(12, bob.messages.size());
    }

    @Test
    void failuresAreReportedAndNeverLeaveARequestOpen() {
        var net = new PhoneNet(2);
        var alice = net.phone("10.0.0.1");
        var bob = net.phone("10.0.0.2");
        bob.accepts = false;
        alice.endpoint.sendMessage(id(1), "ip:10.0.0.2", "hello", 0);
        alice.endpoint.sendMessage(id(2), "ip:10.0.0.9", "anyone", 0);
        assertEquals("in_use", assertThrows(NetException.class,
                () -> alice.endpoint.sendMessage(id(2), "ip:10.0.0.9", "anyone", 0)).code);
        net.tick(400);
        assertEquals(List.of("unsupported", "timeout"), alice.replies.stream().map(PhoneReply::error).toList());
        for (int i = 0; i < PhoneRequests.MAX_PENDING; i++) {
            alice.endpoint.sendMessage(id(100 + i), "ip:10.0.0.9", "x", 0);
        }
        assertEquals("limit", assertThrows(NetException.class,
                () -> alice.endpoint.sendMessage(id(200), "ip:10.0.0.9", "x", 0)).code);
        alice.replies.clear();
        alice.endpoint.shutdown();
        assertEquals(PhoneRequests.MAX_PENDING, alice.replies.size());
        assertTrue(alice.replies.stream().allMatch(r -> "offline".equals(r.error())));
    }

    @Test
    void badTextAndTargetsAreRefusedBeforeAnythingIsSent() {
        var net = new PhoneNet(3);
        var alice = net.phone("10.0.0.1");
        for (var text : new String[] { "", "a".repeat(501), "\u00e9".repeat(251), "bell\u0007", "half \ud800" }) {
            assertEquals("invalid", assertThrows(NetException.class,
                    () -> alice.endpoint.sendMessage(id(1), "ip:10.0.0.2", text, 0)).code, text);
        }
        for (var target : new String[] { "", "two words", "200" }) {
            assertThrows(NetException.class, () -> alice.endpoint.sendMessage(id(1), target, "hi", 0));
        }
        assertTrue(net.log.isEmpty());
    }

    private static byte[] wire(Object... pairs) {
        var out = new LinkedHashMap<String, Object>();
        out.put("v", 1L);
        for (int i = 0; i < pairs.length; i += 2) out.put((String) pairs[i], pairs[i + 1]);
        return Json.writeBytes(out);
    }

    @Test
    void hostileMessagesAreNeverStored() {
        var net = new PhoneNet(4);
        var bob = net.phone("10.0.0.2");
        var from = Ip4.parse("10.0.0.66");
        var good = id(1);
        var bad = List.of(
                wire("m", "MESSAGE", "call", good, "seq", 1, "id", id(2), "from", "1", "to", "2", "text", "x"),
                wire("m", "MESSAGE", "call", good, "seq", 1, "id", good, "from", "<b>", "to", "2", "text", "x"),
                wire("m", "MESSAGE", "call", good, "seq", 1, "id", good, "from", "1", "to", "2", "text", "x".repeat(501)),
                wire("m", "MESSAGE", "call", good, "seq", 1, "id", good, "from", "1", "to", "2", "text", "\u001b[2J"),
                wire("m", "MESSAGE", "call", good, "seq", 1, "id", good, "from", "1", "text", "x"),
                wire("m", "MESSAGE", "call", good, "seq", 1, "id", good, "from", "1", "to", "2", "text", 5L));
        bad.forEach(data -> bob.endpoint.receive(from, 5060, data));
        var random = new Random(9);
        for (int i = 0; i < 2000; i++) {
            var data = wire("m", "MESSAGE", "call", good, "seq", 1, "id", good, "from", "1", "to", "2", "text", "x");
            data[random.nextInt(data.length)] = (byte) random.nextInt(256);
            data = java.util.Arrays.copyOf(data, random.nextInt(data.length + 1));
            bob.endpoint.receive(from, 5060, data);
        }
        assertTrue(bob.messages.isEmpty(), bob.messages.toString());
        // A flood from one address is cut off.
        for (int i = 0; i < 200; i++) {
            var next = id(1000 + i);
            bob.endpoint.receive(from, 5060,
                    wire("m", "MESSAGE", "call", next, "seq", 1, "id", next, "from", "1", "to", "2", "text", "x"));
        }
        assertEquals(60, bob.messages.size());
    }

    @Test
    void signUpSendsAVerifierNotAPasswordAndTakesTheNumberFromTheExchangeOnly() {
        var net = new PhoneNet(5);
        var alice = net.phone("10.0.0.1");
        var exchange = Ip4.parse("10.0.0.5");
        var password = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
        var salt = new byte[16];
        var verifier = Crypto.passwordHash(password, salt, 2000);
        alice.endpoint.signUp(id(1), "10.0.0.5", new SignupRequest(null, salt, 2000, verifier, "Alice"));
        var sent = net.log.getLast();
        assertEquals("SIGNUP", sent.method());
        assertFalse(sent.text().contains("0123456789abcdef"));
        assertTrue(sent.text().contains(Crypto.toHex(verifier)));
        var answer = wire("m", "OK", "call", id(1), "seq", 1, "re", "SIGNUP", "number", "1000", "account", "1000",
                "domain", "tel.craft");
        // Somebody else cannot answer for the exchange.
        alice.endpoint.receive(Ip4.parse("10.0.0.66"), 5060, answer);
        assertTrue(alice.replies.isEmpty());
        alice.endpoint.receive(exchange, 5060, answer);
        var reply = alice.replies.getFirst();
        assertTrue(reply.ok());
        assertEquals("1000", reply.number());
        assertEquals("tel.craft", reply.domain());

        alice.endpoint.signUp(id(2), "10.0.0.5", new SignupRequest(null, salt, 2000, verifier, null));
        alice.endpoint.receive(exchange, 5060, wire("m", "ERROR", "call", id(2), "seq", 1, "code", "closed"));
        assertEquals("closed", alice.replies.getLast().error());
        alice.endpoint.signUp(id(3), "10.0.0.5", new SignupRequest(null, salt, 2000, verifier, null));
        alice.endpoint.receive(exchange, 5060, wire("m", "OK", "call", id(3), "seq", 1, "number", "not a number"));
        assertEquals("invalid", alice.replies.getLast().error());
        assertArrayEquals("0123456789abcdef".getBytes(StandardCharsets.US_ASCII), password);
        assertThrows(NetException.class, () -> new SignupRequest(null, new byte[2], 2000, verifier, null));
        assertThrows(NetException.class, () -> alice.endpoint.signUp(id(4), "not a name",
                new SignupRequest(null, salt, 2000, verifier, null)));
    }
}
