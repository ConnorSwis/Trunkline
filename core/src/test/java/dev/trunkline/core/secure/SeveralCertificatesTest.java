package dev.trunkline.core.secure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.security.Crypto;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** One accepting end with several certificates, chosen by the name the client asks for. */
class SeveralCertificatesTest {
    private static final long DAY = 24 * 3600 * 1000L;
    private final long now = System.currentTimeMillis() / 1000 * 1000;

    private record Site(String name, Crypto.KeyPair owner, Crypto.KeyPair key, byte[] der) {
    }

    private Site site(String name) {
        var owner = Crypto.ed25519KeyPair();
        var key = Crypto.ed25519KeyPair();
        return new Site(name, owner, key, SiteCert.issue(owner.privateSeed(), key.publicKey(), name, now, now + DAY));
    }

    private static SecureStream server(List<Site> sites) {
        var certificates = new ByteArrayOutputStream();
        var seeds = new ByteArrayOutputStream();
        for (var site : sites) {
            certificates.writeBytes(site.der());
            seeds.writeBytes(site.key().privateSeed());
        }
        return SecureStream.server(certificates.toByteArray(), seeds.toByteArray());
    }

    private static boolean move(SecureStream from, SecureStream to) {
        int n = Math.min(Math.min(from.outputSize(), to.networkRoom()), 1000);
        if (n == 0) return false;
        var data = from.peekOutput(n);
        from.consumeOutput(n);
        to.feed(data);
        return true;
    }

    private static SecureStream[] connect(List<Site> sites, String asked, byte[] owner) {
        var client = SecureStream.client(asked, owner);
        var server = server(sites);
        boolean moved = true;
        while (moved) {
            moved = move(client, server);
            moved |= move(server, client);
        }
        return new SecureStream[] { client, server };
    }

    private static void opens(List<Site> sites, String asked, Site expected) {
        // The client accepts only a certificate of this owner for this name, so success proves the choice.
        var ends = connect(sites, asked, expected.owner().publicKey());
        assertEquals(SecureStream.State.OPEN, ends[0].state(), asked + ": " + ends[0].errorMessage());
        assertEquals(SecureStream.State.OPEN, ends[1].state(), asked + ": " + ends[1].errorMessage());
        assertEquals(asked, ends[1].serverName());
    }

    @Test
    void theNameAskedForPicksTheCertificate() {
        var host = site("*.host.craft");
        var ada = site("ada.craft");
        var www = site("www.host.craft");
        var sites = List.of(host, ada, www);
        opens(sites, "ada.craft", ada);
        opens(sites, "bob.host.craft", host);
        // The exact certificate wins over a wildcard which also covers the name.
        opens(sites, "www.host.craft", www);
    }

    @Test
    void aNameNobodyHasGetsTheFirstAndIsRefused() {
        var first = site("one.craft");
        var ends = connect(List.of(first, site("two.craft")), "three.craft", first.owner().publicKey());
        assertEquals("untrusted", ends[0].error());
    }

    @Test
    void thirtyTwoCertificatesAndNoMore() {
        var sites = new ArrayList<Site>();
        for (int i = 0; i < SecureStream.MAX_CERTIFICATES; i++) sites.add(site("s" + i + ".craft"));
        opens(sites, "s31.craft", sites.get(31));
        sites.add(site("late.craft"));
        assertEquals("invalid", assertThrows(NetException.class, () -> server(sites)).code);
    }

    @Test
    void aWrongKeyFailsOnlyTheSiteItBelongsTo() {
        var good = site("good.craft");
        var bad = site("bad.craft");
        var swapped = new Site(bad.name(), bad.owner(), Crypto.ed25519KeyPair(), bad.der());
        var sites = List.of(good, swapped);
        opens(sites, "good.craft", good);
        var ends = connect(sites, "bad.craft", bad.owner().publicKey());
        assertEquals("tls_failed", ends[1].error());
    }
}
