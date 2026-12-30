package dev.trunkline.core.phone;

import static dev.trunkline.core.phone.PhoneState.ACTIVE;
import static dev.trunkline.core.phone.PhoneState.BUSY;
import static dev.trunkline.core.phone.PhoneState.DIALING;
import static dev.trunkline.core.phone.PhoneState.ENDED;
import static dev.trunkline.core.phone.PhoneState.IDLE;
import static dev.trunkline.core.phone.PhoneState.RINGING_IN;
import static dev.trunkline.core.phone.PhoneState.RINGING_OUT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class PhoneEndpointTest {
    private final PhoneNet net = new PhoneNet(7);

    private static void until(PhoneNet net, BooleanSupplier condition, int ticks, String what) {
        for (int i = 0; i < ticks && !condition.getAsBoolean(); i++) net.tick(1);
        assertTrue(condition.getAsBoolean(), what);
    }

    private long sent(String method, Ip4 from) {
        return net.log.stream().filter(s -> s.method().equals(method) && s.from().equals(from)).count();
    }

    private static PhoneConfig account(String number, String domain, String exchange, String password) {
        return new PhoneConfig(number, domain, exchange, null,
                password == null ? null : password.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aCallRingsIsAnsweredAndIsHungUp() {
        var a = net.phone("10.0.1.10");
        var b = net.phone("10.0.2.10");
        var id = a.dialIp(b);
        assertEquals(DIALING, a.state());
        until(net, () -> b.state() == RINGING_IN && a.state() == RINGING_OUT, 10, "ringing");
        assertTrue(b.endpoint.status().awaitingConsent());
        assertEquals("ip:10.0.1.10", b.endpoint.status().peer());
        assertNull(b.endpoint.leg());
        assertTrue(b.answer());
        until(net, () -> a.state() == ACTIVE && b.state() == ACTIVE, 10, "active");
        assertEquals(id, b.endpoint.status().callId());
        assertTrue(a.endpoint.leg().consented() && b.endpoint.leg().consented());
        net.tick(700);
        assertEquals(ACTIVE, a.state());
        assertEquals(ACTIVE, b.state());
        assertTrue(sent("KEEPALIVE", a.address) >= 6);
        a.endpoint.hangup();
        assertEquals(ENDED, a.state());
        until(net, () -> b.state() == ENDED, 5, "other side ended");
        assertEquals("hangup", b.reason());
        net.tick(110);
        assertEquals(IDLE, a.state());
        assertEquals(1, sent("BYE", a.address), "the answered BYE is not repeated");
    }

    @Test
    void declineBusyAndCancel() {
        var a = net.phone("10.0.0.1");
        var b = net.phone("10.0.0.2");
        var c = net.phone("10.0.0.3");
        a.dialIp(b);
        net.tick(3);
        assertFalse(b.endpoint.decline("nonsense"));
        assertTrue(b.endpoint.decline(b.endpoint.status().callId()));
        until(net, () -> a.state() == ENDED, 10, "declined");
        assertEquals("declined", a.reason());

        a.dialIp(b);
        net.tick(3);
        b.answer();
        net.tick(3);
        // A second caller waits; only a third is told the phone is busy (calls.md 2).
        var d = net.phone("10.0.0.4");
        d.dialIp(b);
        until(net, () -> d.state() == RINGING_OUT, 10, "waiting");
        c.dialIp(b);
        until(net, () -> c.state() == BUSY, 10, "busy");
        assertEquals("busy", c.reason());
        assertEquals(ACTIVE, b.state());
        assertThrows(NetException.class, () -> b.dialIp(c));
        d.endpoint.hangup();
        net.tick(3);
        a.endpoint.hangup();
        net.tick(3);

        c.dialIp(b);
        net.tick(3);
        assertEquals(RINGING_IN, b.state());
        c.endpoint.hangup();
        until(net, () -> b.state() == ENDED, 10, "cancelled");
        assertEquals("cancelled", b.reason());
    }

    @Test
    void retransmissionBacksOffAndGivesUp() {
        var a = net.phone("10.0.0.1");
        a.dial("ip:10.0.0.99");
        net.tick(330);
        var times = net.log.stream().filter(s -> s.method().equals("INVITE")).map(PhoneNet.Sent::at).toList();
        assertEquals(List.of(0L, 10L, 30L, 70L, 150L, 230L, 310L), times);
        assertEquals(ENDED, a.state());
        assertEquals("timeout", a.reason());
    }

    @Test
    void ringingStopsAfterFortyFiveSeconds() {
        var a = net.phone("10.0.0.1");
        var b = net.phone("10.0.0.2");
        a.dialIp(b);
        net.tick(890);
        assertEquals(RINGING_OUT, a.state());
        assertEquals(RINGING_IN, b.state());
        net.tick(40);
        assertEquals(ENDED, a.state());
        assertEquals(ENDED, b.state());
        assertEquals("no_answer", a.reason());
    }

    @Test
    void aSilentPeerIsDroppedAfterFifteenSeconds() {
        var a = net.phone("10.0.0.1");
        var b = net.phone("10.0.0.2");
        a.dialIp(b);
        net.tick(3);
        b.answer();
        net.tick(100);
        b.cut = true;
        net.tick(190);
        assertEquals(ACTIVE, a.state());
        net.tick(130);
        assertEquals(ENDED, a.state());
        assertEquals("timeout", a.reason());
        // The cut side ends too (earlier, so by now it may show idle again): its own sends were failing.
        assertTrue(b.history.stream().anyMatch(st -> st.state() == ENDED && "link_down".equals(st.reason())),
                b.history.toString());
    }

    @Test
    void aPeerThatForgotTheCallSaysSo() {
        var a = net.phone("10.0.0.1");
        var b = net.phone("10.0.0.2");
        a.dialIp(b);
        net.tick(3);
        b.answer();
        net.tick(3);
        var reborn = net.phone("10.0.0.2"); // the computer rebooted
        net.tick(110);
        assertEquals(ENDED, a.state());
        assertEquals("peer_lost", a.reason());
        assertEquals(IDLE, reborn.state());
    }

    @Test
    void simultaneousCallsBecomeOneCall() {
        for (long seed = 1; seed <= 40; seed++) {
            var net = new PhoneNet(seed);
            net.jitter = 4;
            var a = net.phone("10.0.0.1");
            var b = net.phone("10.0.0.2");
            var first = a.endpoint.dial("ip:10.0.0.2", true);
            var second = b.endpoint.dial("ip:10.0.0.1", seed % 2 == 0); // half: b was dialled by a program
            until(net, () -> a.state() == ACTIVE && b.state() == ACTIVE, 100, "seed " + seed);
            net.tick(400);
            assertEquals(ACTIVE, a.state(), "seed " + seed);
            assertEquals(ACTIVE, b.state(), "seed " + seed);
            var id = a.endpoint.status().callId();
            assertEquals(id, b.endpoint.status().callId());
            assertEquals(first.compareTo(second) < 0 ? first : second, id);
            assertTrue(a.endpoint.leg().consented());
            assertEquals(seed % 2 == 0, b.endpoint.leg().consented(), "consent follows the person, not the call");
        }
    }

    @Test
    void anExchangeBeingAskedCannotTurnItsOwnCallIntoOurs() {
        var exchange = net.new Exchange("10.0.0.53");
        var a = net.phone("10.0.0.1");
        a.endpoint.configure(account("100", null, "10.0.0.53", null));
        var mine = a.dial("101");
        a.endpoint.receive(exchange.address, 5060, ("{\"v\":1,\"m\":\"INVITE\",\"call\":\"00000000\",\"seq\":1,"
                + "\"from\":\"101\",\"to\":\"100\"}").getBytes(StandardCharsets.UTF_8));
        assertEquals(DIALING, a.state());
        assertEquals(mine, a.endpoint.status().callId());
    }

    @Test
    void registrationUsesTheChallengeAndCallsAreRedirected() {
        var exchange = net.new Exchange("10.0.0.53");
        exchange.passwords.put("100", "secret");
        exchange.passwords.put("101", "other");
        var a = net.phone("10.0.1.1");
        var b = net.phone("10.0.2.1");
        a.endpoint.configure(account("100", null, "10.0.0.53", "secret"));
        b.endpoint.configure(account("101", null, "10.0.0.53", "other"));
        until(net, () -> a.endpoint.status().registered() && b.endpoint.status().registered(), 20, "registered");
        assertFalse(net.log.stream().anyMatch(s -> s.text().contains("secret")), "no password on the wire");
        a.dial("101");
        until(net, () -> b.state() == RINGING_IN, 20, "redirected");
        assertEquals("100", b.endpoint.status().peer());
        b.answer();
        until(net, () -> a.state() == ACTIVE, 20, "active");
        assertEquals(b.address, a.endpoint.status().peerAddress());
        net.tick(3000);
        assertTrue(a.endpoint.status().registered(), "refreshed");
        assertTrue(sent("REGISTER", a.address) >= 4);
        assertEquals(1, a.hashes, "the verifier is computed once per challenge salt");
        a.endpoint.hangup();
        net.tick(3);
        a.dial("999");
        until(net, () -> a.state() == ENDED, 20, "unknown number");
        assertEquals("not_found", a.reason());
    }

    @Test
    void aWrongPasswordDoesNotRegister() {
        var exchange = net.new Exchange("10.0.0.53");
        exchange.passwords.put("100", "secret");
        var a = net.phone("10.0.1.1");
        a.endpoint.configure(account("100", null, "10.0.0.53", "guess"));
        net.tick(30);
        assertFalse(a.endpoint.status().registered());
        assertEquals("denied", a.endpoint.status().reason());
        assertEquals(2, sent("REGISTER", a.address), "no hammering");
    }

    @Test
    void afterAChangeOfNetworkTheExchangeIsToldTheOldAddress() {
        var exchange = net.new Exchange("10.0.0.53");
        exchange.passwords.put("100", "secret");
        var a = net.phone("10.0.1.1");
        a.endpoint.configure(account("100", null, "10.0.0.53", "secret"));
        until(net, () -> a.endpoint.status().registered(), 20, "registered");
        assertTrue(exchange.registers.stream().noneMatch(m -> m.containsKey("was")));
        a.move("10.0.3.1");
        net.tick(30);
        assertEquals("10.0.1.1", exchange.registers.getLast().get("was"));
    }

    @Test
    void theExchangeOfADomainIsFoundByDns() {
        var dns = net.new Dns("10.255.0.53");
        var exchange = net.new Exchange("10.0.0.7");
        exchange.open = true;
        dns.exchanges.put("acme.craft", exchange.address);
        var a = net.phone("10.0.1.1");
        var b = net.phone("10.0.2.1");
        b.endpoint.configure(account("101", "acme.craft", null, null));
        until(net, () -> b.endpoint.status().registered(), 20, "registered by SRV");
        a.dial("101@acme.craft");
        until(net, () -> b.state() == RINGING_IN, 30, "found through DNS");
        b.answer();
        until(net, () -> a.state() == ACTIVE, 20, "active");
        a.endpoint.hangup();
        net.tick(3);
        a.dial("101@nowhere.craft");
        until(net, () -> a.state() == ENDED, 40, "no such domain");
        assertEquals("not_found", a.reason());
    }

    @Test
    void huntListsAreTriedInOrder() {
        var exchange = net.new Exchange("10.0.0.53");
        exchange.open = true;
        exchange.ringSeconds = 5;
        var a = net.phone("10.0.1.1");
        var busy = net.phone("10.0.3.1");
        var silent = net.phone("10.0.3.2");
        var last = net.phone("10.0.3.3");
        var other = net.phone("10.0.3.4");
        other.dialIp(busy);
        net.tick(3);
        busy.answer();
        // With a second caller waiting too, the first in line has no room left.
        var waiting = net.phone("10.0.3.5");
        net.tick(3);
        waiting.dialIp(busy);
        net.tick(3);
        a.endpoint.configure(account("100", null, "10.0.0.53", null));
        exchange.redirects.put("500", List.of("ip:10.0.3.1", "garbage!!", "ip:10.0.3.2", "ip:10.0.3.3"));
        a.dial("500");
        until(net, () -> silent.state() == RINGING_IN, 30, "second in line");
        assertEquals(IDLE, last.state());
        until(net, () -> last.state() == RINGING_IN, 140, "moves on after the ring time");
        assertEquals(ENDED, silent.state());
        last.answer();
        until(net, () -> a.state() == ACTIVE, 20, "answered by the third");
        assertEquals(last.address, a.endpoint.status().peerAddress());
    }

    @Test
    void redirectsAreLimitedAndLoopsEnd() {
        var exchange = net.new Exchange("10.0.0.53");
        exchange.open = true;
        for (int i = 0; i < 6; i++) exchange.redirects.put("" + i, List.of("" + (i + 1)));
        var a = net.phone("10.0.1.1");
        a.endpoint.configure(account("100", null, "10.0.0.53", null));
        a.dial("0");
        until(net, () -> a.state() == ENDED, 60, "too many");
        assertEquals("too_many_redirects", a.reason());
        exchange.redirects.put("7", List.of("8"));
        exchange.redirects.put("8", List.of("7"));
        a.dial("7");
        until(net, () -> a.state() == ENDED && "loop".equals(a.reason()), 60, "loop");
    }

    @Test
    void aProgramDialledCallNeedsAHumanBeforeItCounts() {
        var a = net.phone("10.0.0.1");
        var b = net.phone("10.0.0.2");
        var id = a.endpoint.dial("ip:10.0.0.2", false);
        assertTrue(a.endpoint.status().awaitingConsent());
        net.tick(3);
        b.answer();
        net.tick(3);
        assertEquals(ACTIVE, a.state());
        assertFalse(a.endpoint.leg().consented());
        assertFalse(a.endpoint.confirm("another-call"));
        assertTrue(a.endpoint.confirm(id));
        assertTrue(a.endpoint.leg().consented());
        a.endpoint.revokeConsent(id);
        assertFalse(a.endpoint.leg().consented());
        a.endpoint.hangup();
        net.tick(3);
        var next = a.endpoint.dial("ip:10.0.0.2", false);
        assertNotEquals(id, next);
        assertFalse(a.endpoint.confirm(id), "consent for an earlier call does not carry over");
        net.tick(3);
        assertFalse(b.endpoint.confirm(next), "a ringing call is answered, not confirmed");
    }

    @Test
    void messagesFromOtherAddressesCannotTouchACall() {
        var a = net.phone("10.0.0.1");
        var b = net.phone("10.0.0.2");
        var id = a.dialIp(b);
        net.tick(3);
        var evil = Ip4.parse("10.6.6.6");
        for (var method : List.of("OK", "BUSY", "DECLINE", "ERROR", "REDIRECT", "BYE", "CANCEL", "RINGING", "ACK")) {
            var data = ("{\"v\":1,\"m\":\"" + method + "\",\"call\":\"" + id
                    + "\",\"seq\":1,\"targets\":[\"ip:10.6.6.6\"],\"code\":\"no_call\"}").getBytes(StandardCharsets.UTF_8);
            a.endpoint.receive(evil, 5060, data);
            b.endpoint.receive(evil, 5060, data);
            a.endpoint.receive(b.address, 9999, data); // right address, wrong port
        }
        assertEquals(RINGING_OUT, a.state());
        assertEquals(RINGING_IN, b.state());
        b.answer();
        net.tick(3);
        for (var method : List.of("BYE", "CANCEL", "ERROR", "KEEPALIVE")) {
            a.endpoint.receive(evil, 5060, ("{\"v\":1,\"m\":\"" + method + "\",\"call\":\"" + id
                    + "\",\"seq\":1,\"code\":\"no_call\"}").getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(ACTIVE, a.state());
        assertEquals(b.address, a.endpoint.leg().peerAddress());
    }

    @Test
    void malformedAndFloodedInputIsHarmless() {
        var a = net.phone("10.0.0.1");
        var evil = Ip4.parse("10.6.6.6");
        var random = new Random(3);
        for (var text : List.of("", "[]", "null", "{", "{\"v\":2}", "{\"v\":1,\"m\":5}",
                "{\"v\":1,\"m\":\"INVITE\",\"call\":\"../..\",\"seq\":1,\"from\":\"x\"}",
                "{\"v\":1,\"m\":\"INVITE\",\"call\":\"abcdefab\",\"seq\":-1,\"from\":\"x\"}",
                "{\"v\":1,\"m\":\"INVITE\",\"call\":\"abcdefab\",\"seq\":1,\"from\":\"\\u001b[2J\"}",
                "{\"v\":1,\"m\":\"INVITE\",\"call\":\"abcdefab\",\"seq\":99999999999999999999,\"from\":\"x\"}",
                "[".repeat(4000))) {
            a.endpoint.receive(evil, 5060, text.getBytes(StandardCharsets.UTF_8));
            a.endpoint.receiveDns(evil, 53, text.getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(IDLE, a.state());
        var valid = "{\"v\":1,\"m\":\"INVITE\",\"call\":\"abcdefab\",\"seq\":1,\"from\":\"100\",\"to\":\"1\"}";
        for (int i = 0; i < 20_000; i++) {
            var bytes = valid.getBytes(StandardCharsets.UTF_8);
            for (int j = random.nextInt(4); j >= 0; j--) bytes[random.nextInt(bytes.length)] = (byte) random.nextInt(256);
            a.endpoint.receive(evil, 1 + random.nextInt(3), bytes);
            if (i % 100 == 0) net.tick(1);
        }
        net.log.clear();
        for (int i = 0; i < 500; i++) {
            a.endpoint.receive(evil, 5060, ("{\"v\":1,\"m\":\"INVITE\",\"call\":\"" + String.format("%08x", i)
                    + "\",\"seq\":1,\"from\":\"x\"}").getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(net.log.size() <= 21, "replies to strangers are limited: " + net.log.size());
    }

    @Test
    void repeatedRingingFromOneAddressIsCutOff() {
        var a = net.phone("10.0.0.1");
        var b = net.phone("10.0.0.2");
        for (int i = 0; i < 6; i++) {
            a.dialIp(b);
            net.tick(3);
            assertEquals(RINGING_IN, b.state());
            a.endpoint.hangup();
            net.tick(3);
        }
        a.dialIp(b);
        until(net, () -> a.state() == BUSY, 10, "seventh ring within a minute is refused");
        net.tick(1300);
        a.dialIp(b);
        net.tick(3);
        assertEquals(RINGING_IN, b.state());
    }

    @Test
    void dialRejectsBadInput() {
        var a = net.phone("10.0.0.1");
        for (var bad : List.of("", "ip:", "ip:1.2.3", "ip:255.255.255.255", "ip:1.2.3.4:0", "a b", "1@bad_domain",
                "1".repeat(40))) {
            assertThrows(NetException.class, () -> a.dial(bad), bad);
        }
        assertThrows(NetException.class, () -> a.dial("100"), "no exchange");
        assertThrows(NetException.class, () -> new PhoneConfig("a b", null, null, null, null));
        assertThrows(NetException.class, () -> new PhoneConfig("1", null, "not a name", null, null));
        assertThrows(NetException.class, () -> new PhoneConfig("1", null, "300.1.1.1", null, null));
        assertNotNull(new PhoneConfig("1", "acme.craft", "10.0.0.1:5061", null, null));
    }

    /**
     * Whole calls over a network that loses, duplicates and reorders: whatever happens, both sides end up
     * agreeing, and nothing stays up after a hang-up.
     */
    @Test
    void callsSurviveLossDuplicationAndReordering() {
        int connected = 0;
        for (long seed = 1; seed <= 300; seed++) {
            var net = new PhoneNet(seed);
            net.loss = 0.2;
            net.duplicate = 0.2;
            net.jitter = 12;
            var exchange = net.new Exchange("10.0.0.53");
            exchange.passwords.put("101", "pw");
            exchange.passwords.put("100", "pw");
            var a = net.phone("10.0.1.1");
            var b = net.phone("10.0.2.1");
            a.endpoint.configure(account("100", null, "10.0.0.53", "pw"));
            b.endpoint.configure(account("101", null, "10.0.0.53", "pw"));
            for (int i = 0; i < 1500 && !(a.endpoint.status().registered() && b.endpoint.status().registered()); i++) {
                net.tick(1);
            }
            assertTrue(b.endpoint.status().registered(), "seed " + seed);
            a.dial("101");
            for (int i = 0; i < 900 && b.state() != RINGING_IN && a.state() != ENDED; i++) net.tick(1);
            if (b.state() != RINGING_IN) continue;
            b.answer();
            for (int i = 0; i < 400 && !(a.state() == ACTIVE && b.state() == ACTIVE); i++) net.tick(1);
            if (a.state() != ACTIVE || b.state() != ACTIVE) {
                net.tick(1400);
                assertNotEquals(ACTIVE, a.state(), "seed " + seed);
                assertNotEquals(ACTIVE, b.state(), "seed " + seed);
                continue;
            }
            connected++;
            net.tick(100);
            var ender = seed % 2 == 0 ? a : b;
            ender.endpoint.hangup();
            net.tick(700);
            assertNotEquals(ACTIVE, a.state(), "seed " + seed);
            assertNotEquals(ACTIVE, b.state(), "seed " + seed);
            assertNotEquals(RINGING_IN, b.state(), "a late INVITE rang again, seed " + seed);
            for (var phone : List.of(a, b)) {
                assertEquals(1, phone.history.stream().filter(s -> s.state() == ACTIVE).map(PhoneStatus::callId)
                        .distinct().count(), "seed " + seed);
            }
        }
        assertTrue(connected >= 270, "connected " + connected + " of 300");
    }

    @Test
    void manyNameLookupsDoNotLoseTheRegistration() {
        var a = net.phone("10.0.0.1");
        var dns = Ip4.parse("10.0.0.53");
        a.dns.add(dns);
        a.endpoint.configure(account("100", "tel.craft", "tel.craft", "pw"));
        for (int i = 0; i < 6; i++) a.endpoint.sendMessage("0000000" + i, "101", "hi", 1);
        var exchange = net.new Exchange("10.0.0.5");
        exchange.open = true;
        net.new Dns("10.0.0.53").exchanges.put("tel.craft", exchange.address);
        until(net, () -> a.endpoint.status().registered(), 2000, "registered once the name answers");
    }
}
