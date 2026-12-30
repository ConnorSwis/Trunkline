package dev.trunkline.core.unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.registry.DnsNames;
import dev.trunkline.core.security.Crypto;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ValueTest {
    private static byte[] hex(String text) {
        return Crypto.fromHex(text);
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    @Test
    void addressesParseStrictly() {
        assertEquals("10.255.0.53", Ip4.parse("10.255.0.53").toString());
        assertEquals("255.255.255.255", Ip4.parse("255.255.255.255").toString());
        for (var bad : new String[] { "", "1.2.3", "1.2.3.4.5", "256.0.0.1", "01.2.3.4", "1.2.3.-4", " 1.2.3.4",
                "1.2.3.4 ", "a.b.c.d", "1..2.3", "0x1.2.3.4", "1.2.3.4444", "１.2.3.4" }) {
            assertThrows(IllegalArgumentException.class, () -> Ip4.parse(bad), bad);
        }
        var cidr = Cidr.parse("10.0.1.5/24");
        assertEquals("10.0.1.0", cidr.network().toString());
        assertTrue(cidr.contains(Ip4.parse("10.0.1.200")));
        assertFalse(cidr.contains(Ip4.parse("10.0.2.1")));
        assertTrue(Cidr.parse("0.0.0.0/0").contains(Ip4.parse("8.8.8.8")));
        for (var bad : new String[] { "10.0.0.1", "10.0.0.1/", "10.0.0.1/33", "10.0.0.1/08", "10.0.0.1/-1" }) {
            assertThrows(IllegalArgumentException.class, () -> Cidr.parse(bad), bad);
        }
        var id = DeviceId.parse("02:00:5e:10:00:ff");
        assertEquals("02:00:5e:10:00:ff", id.toString());
        assertThrows(IllegalArgumentException.class, () -> DeviceId.parse("02-00-5e-10-00-ff"));
    }

    @Test
    void jsonRoundTripsAndRejectsBadInput() {
        var value = Json.parse("{\"a\":[1,-2.5,true,null,\"x\\u00e9\\n\"],\"b\":{}}", 1000);
        assertEquals(value, Json.parse(Json.write(value), 1000));
        assertEquals(1L, ((List<?>) ((Map<?, ?>) value).get("a")).get(0));
        for (var bad : new String[] { "", "{", "}", "{\"a\":1,}", "[1,]", "01", "1.", "+1", "NaN", "1e999", "\"\u0001\"",
                "\"\\x\"", "{\"a\":1}x", "{\"a\":1,\"a\":2}", "tru", "[".repeat(17) + "]".repeat(17) }) {
            assertThrows(Json.JsonException.class, () -> Json.parse(bad, 1000), bad);
        }
        Json.parse("[".repeat(16) + "]".repeat(16), 1000);
        assertThrows(Json.JsonException.class, () -> Json.parse("\"" + "x".repeat(100) + "\"", 50));
        assertThrows(Json.JsonException.class, () -> Json.parse(new byte[] { '"', (byte) 0xff, '"' }, 100));
        var random = new Random(3);
        var alphabet = "{}[]\",:\\u0123456789.eE+-truefalsn ";
        for (int i = 0; i < 50_000; i++) {
            var text = new StringBuilder();
            for (int j = random.nextInt(30); j > 0; j--) text.append(alphabet.charAt(random.nextInt(alphabet.length())));
            try {
                Json.parse(text.toString(), 100);
            } catch (Json.JsonException expected) {
                // the only acceptable failure
            }
        }
    }

    @Test
    void cryptoMatchesPublishedVectors() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                Crypto.toHex(Crypto.sha256(ascii("abc"))));
        assertEquals("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
                Crypto.toHex(Crypto.hmacSha256(ascii("Jefe"), ascii("what do ya want for nothing?"))));
        assertEquals("b613679a0814d9ec772f95d778c35fc5ff1697c493715653c6c712144292c5ad",
                Crypto.toHex(Crypto.hmacSha256(new byte[0], new byte[0])));
        assertEquals("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
                Crypto.toHex(Crypto.passwordHash(ascii("password"), ascii("salt"), 1)));
        assertEquals("ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43",
                Crypto.toHex(Crypto.passwordHash(ascii("password"), ascii("salt"), 2)));
        var seed = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60");
        var pub = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");
        var signature = hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155"
                + "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b");
        assertArrayEquals(signature, Crypto.ed25519Sign(seed, new byte[0]));
        assertTrue(Crypto.ed25519Verify(pub, new byte[0], signature));
        assertFalse(Crypto.ed25519Verify(pub, new byte[1], signature));
        assertFalse(Crypto.ed25519Verify(new byte[32], new byte[0], signature));
        assertFalse(Crypto.ed25519Verify(new byte[5], new byte[0], signature));
        var pair = Crypto.ed25519KeyPair();
        assertTrue(Crypto.ed25519Verify(pair.publicKey(), seed, Crypto.ed25519Sign(pair.privateSeed(), seed)));
        assertThrows(IllegalArgumentException.class, () -> Crypto.randomBytes(1 << 20));
    }

    @Test
    void dnsNames() {
        assertTrue(DnsNames.isHostName("www.acme-1.craft"));
        assertTrue(DnsNames.isRecordName("*.acme.craft"));
        assertTrue(DnsNames.isRecordName("_irc._stream.acme.craft"));
        for (var bad : new String[] { "", ".", "a..b", "A.craft", "a b", "a.*.craft", "*.craft_", "x".repeat(64),
                ("abc.".repeat(70)) + "craft" }) {
            assertFalse(DnsNames.isRecordName(bad), bad);
        }
        assertFalse(DnsNames.isHostName("*.acme.craft"));
    }
}
