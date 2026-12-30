package dev.trunkline.core.secure;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.security.Crypto;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Random;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class SecureTest {
    private static final long DAY = 24 * 3600 * 1000L;
    private final Crypto.KeyPair owner = Crypto.ed25519KeyPair();
    private final Crypto.KeyPair site = Crypto.ed25519KeyPair();
    private final long now = System.currentTimeMillis() / 1000 * 1000;

    private byte[] cert(String host, long from, long to) {
        return SiteCert.issue(owner.privateSeed(), site.publicKey(), host, from, to);
    }

    private byte[] cert(String host) {
        return cert(host, now, now + DAY);
    }

    private static String code(Runnable action) {
        return assertThrows(NetException.class, action::run).code;
    }

    // ---- certificates ----

    @Test
    void certificateVerifiesOnlyForItsOwnerHostAndTime() {
        var der = cert("shop.acme.craft");
        assertArrayEquals(site.publicKey(), SiteCert.verify(der, owner.publicKey(), "shop.acme.craft", now));
        assertEquals("untrusted", code(() -> SiteCert.verify(der, Crypto.ed25519KeyPair().publicKey(), "shop.acme.craft", now)));
        assertEquals("untrusted", code(() -> SiteCert.verify(der, owner.publicKey(), "acme.craft", now)));
        assertEquals("expired", code(() -> SiteCert.verify(der, owner.publicKey(), "shop.acme.craft", now + DAY + 1000)));
        assertEquals("expired", code(() -> SiteCert.verify(der, owner.publicKey(), "shop.acme.craft", now - 1000)));
        var changed = der.clone();
        changed[changed.length / 2] ^= 1;
        assertEquals("untrusted", code(() -> SiteCert.verify(changed, owner.publicKey(), "shop.acme.craft", now)));
        assertEquals("untrusted", code(() -> SiteCert.verify(new byte[] { 1, 2, 3 }, owner.publicKey(), "a.craft", now)));
    }

    @Test
    void wildcardCoversExactlyOneLabel() {
        var der = cert("*.acme.craft");
        SiteCert.verify(der, owner.publicKey(), "shop.acme.craft", now);
        assertEquals("untrusted", code(() -> SiteCert.verify(der, owner.publicKey(), "acme.craft", now)));
        assertEquals("untrusted", code(() -> SiteCert.verify(der, owner.publicKey(), "a.b.acme.craft", now)));
        assertEquals("invalid", code(() -> cert("*.craft")));
        assertEquals("invalid", code(() -> cert("*.a.acme.craft")));
    }

    @Test
    void lifetimeIsAtMostThirtyDays() {
        cert("acme.craft", now, now + 30 * DAY);
        assertEquals("invalid", code(() -> cert("acme.craft", now, now + 30 * DAY + 1000)));
        assertEquals("invalid", code(() -> cert("acme.craft", now, now)));
    }

    // ---- streams ----

    /** Carries everything both ways in small pieces, optionally changing what the server says. */
    private static void exchange(SecureStream client, SecureStream server, UnaryOperator<byte[]> fromServer) {
        boolean moved = true;
        while (moved) {
            moved = move(client, server, UnaryOperator.identity());
            moved |= move(server, client, fromServer);
        }
    }

    private static boolean move(SecureStream from, SecureStream to, UnaryOperator<byte[]> change) {
        int n = Math.min(Math.min(from.outputSize(), to.networkRoom()), 1000);
        if (n == 0) return false;
        var data = from.peekOutput(n);
        from.consumeOutput(n);
        to.feed(change.apply(data));
        return true;
    }

    private SecureStream[] pair(String certHost, String askedHost, byte[] ownerPublic, long from, long to) {
        var client = SecureStream.client(askedHost, ownerPublic);
        var server = SecureStream.server(cert(certHost, from, to), site.privateSeed());
        exchange(client, server, UnaryOperator.identity());
        return new SecureStream[] { client, server };
    }

    private SecureStream[] open() {
        var ends = pair("acme.craft", "acme.craft", owner.publicKey(), now, now + DAY);
        assertEquals(SecureStream.State.OPEN, ends[0].state(), ends[0].errorMessage());
        assertEquals(SecureStream.State.OPEN, ends[1].state(), ends[1].errorMessage());
        return ends;
    }

    @Test
    void handshakeFailuresHaveTheirCodesAndReachTheServer() {
        var wrongKey = pair("acme.craft", "acme.craft", Crypto.ed25519KeyPair().publicKey(), now, now + DAY);
        assertEquals("untrusted", wrongKey[0].error());
        assertEquals("tls_failed", wrongKey[1].error());
        var wrongHost = pair("acme.craft", "other.acme.craft", owner.publicKey(), now, now + DAY);
        assertEquals("untrusted", wrongHost[0].error());
        var expired = pair("acme.craft", "acme.craft", owner.publicKey(), now - DAY, now - 2000);
        assertEquals("expired", expired[0].error());
        assertEquals(0, expired[0].write(new byte[] { 1 }));
        assertNull(expired[0].read(10));
    }

    @Test
    void serverKeyMustBelongToTheCertificate() {
        assertEquals("invalid", code(() -> SecureStream.server(cert("acme.craft"), Crypto.ed25519KeyPair().privateSeed())));
    }

    @Test
    void largeTransferWaitsForTheReader() {
        var ends = open();
        var data = new byte[1 << 20];
        new Random(1).nextBytes(data);
        var received = new ByteArrayOutputStream();
        int sent = 0;
        int refused = 0;
        while (received.size() < data.length) {
            int n = ends[0].write(java.util.Arrays.copyOfRange(data, sent, data.length));
            sent += n;
            if (n == 0) refused++;
            exchange(ends[0], ends[1], UnaryOperator.identity());
            assertTrue(ends[1].available() < 64 * 1024, "plain buffer is bounded");
            assertTrue(ends[0].outputSize() < 64 * 1024, "output is bounded");
            // A slow reader.
            var chunk = ends[1].read(5000);
            if (chunk != null) received.writeBytes(chunk);
        }
        assertArrayEquals(data, received.toByteArray());
        assertTrue(refused > 0, "the writer was held back");
    }

    @Test
    void halfCloseLeavesTheOtherDirectionOpen() {
        var ends = open();
        ends[0].write("request".getBytes());
        ends[0].closeOutput();
        exchange(ends[0], ends[1], UnaryOperator.identity());
        assertEquals("request", new String(ends[1].read(100)));
        assertTrue(ends[1].inboundClosed());
        assertNull(ends[1].error());
        assertEquals(0, ends[0].write(new byte[] { 1 }));
        assertTrue(ends[1].write("reply".getBytes()) == 5);
        ends[1].closeOutput();
        exchange(ends[0], ends[1], UnaryOperator.identity());
        ends[0].endOfInput(null);
        assertNull(ends[0].error());
        assertEquals("reply", new String(ends[0].read(100)));
        assertTrue(ends[0].inboundClosed());
    }

    @Test
    void changedBytesAreRefused() {
        var ends = open();
        ends[1].write("balance 100".getBytes());
        exchange(ends[0], ends[1], bytes -> {
            bytes[bytes.length - 3] ^= 1;
            return bytes;
        });
        assertEquals("tls_failed", ends[0].error());
        assertNull(ends[0].read(100));
    }

    @Test
    void changedHandshakeIsRefused() {
        var client = SecureStream.client("acme.craft", owner.publicKey());
        var server = SecureStream.server(cert("acme.craft"), site.privateSeed());
        var first = new boolean[] { true };
        exchange(client, server, bytes -> {
            if (first[0]) bytes[60] ^= 1;
            first[0] = false;
            return bytes;
        });
        assertTrue(client.error() != null);
        assertFalse(client.state() == SecureStream.State.OPEN);
    }

    @Test
    void anEndWithoutGoodbyeIsAFailure() {
        var ends = open();
        ends[1].write(new byte[3000]);
        var part = ends[1].peekOutput(1000);
        ends[0].feed(part);
        ends[0].endOfInput(null);
        assertEquals("tls_failed", ends[0].error());
        var clean = open();
        clean[0].endOfInput(null);
        assertEquals("tls_failed", clean[0].error());
    }

    @Test
    void plainTextNeverAppearsOnTheWire() {
        var ends = open();
        ends[0].write("the secret password".getBytes());
        var wire = new String(ends[0].peekOutput(ends[0].outputSize()), StandardCharsets.ISO_8859_1);
        assertFalse(wire.contains("secret"));
    }

    // ---- signed statements ----

    private String token(String purpose, long at, long life) {
        return Signed.sign(site.privateSeed(), cert("acme.craft", at, at + 30 * DAY), purpose, Map.of("amount", 5L), at, life);
    }

    @Test
    void signedStatementsVerifyForOnePurposeOwnerAndTime() {
        var token = token("receipt", now, 60_000);
        assertEquals("acme.craft", Signed.issuer(token));
        var verified = Signed.verify(token, "receipt", owner.publicKey(), now + 1000);
        assertEquals("acme.craft", verified.issuer());
        assertEquals(5L, verified.payload().get("amount"));
        assertEquals(now + 60_000, verified.payload().get("exp"));
        assertEquals("untrusted", code(() -> Signed.verify(token, "call", owner.publicKey(), now)));
        assertEquals("untrusted", code(() -> Signed.verify(token, "receipt", Crypto.ed25519KeyPair().publicKey(), now)));
        assertEquals("expired", code(() -> Signed.verify(token, "receipt", owner.publicKey(), now + 61_000)));
        var parts = token.split("\\.");
        var other = token("receipt", now + 1000, 60_000).split("\\.");
        assertEquals("untrusted",
                code(() -> Signed.verify(other[0] + "." + parts[1] + "." + parts[2], "receipt", owner.publicKey(), now + 2000)));
        assertEquals("invalid", code(() -> Signed.verify(token + "=", "receipt", owner.publicKey(), now)));
        assertEquals("invalid", code(() -> Signed.verify("x".repeat(5000), "receipt", owner.publicKey(), now)));
        assertEquals("too_large", code(() -> Signed.sign(site.privateSeed(), cert("acme.craft"), "receipt",
                Map.of("x", "y".repeat(4000)), now, 1000)));
        assertEquals("invalid", code(() -> Signed.sign(site.privateSeed(), cert("acme.craft"), "receipt",
                Map.of("iss", "bank.craft"), now, 1000)));
        assertEquals("invalid", code(() -> Signed.sign(site.privateSeed(), cert("*.acme.craft"), "receipt",
                Map.of(), now, 1000)));
    }

    @Test
    void onlyEndorsementsOutliveTheirCertificate() {
        var endorsement = token(Signed.ENDORSE, now, 90 * DAY);
        Signed.verify(endorsement, Signed.ENDORSE, owner.publicKey(), now + 60 * DAY);
        assertEquals("expired", code(() -> Signed.verify(endorsement, Signed.ENDORSE, owner.publicKey(), now + 91 * DAY)));
        var receipt = token("receipt", now, 90 * DAY);
        assertEquals("expired", code(() -> Signed.verify(receipt, "receipt", owner.publicKey(), now + 60 * DAY)));
        assertEquals("invalid", code(() -> token("receipt", now, 90 * DAY + 1)));
    }
}
