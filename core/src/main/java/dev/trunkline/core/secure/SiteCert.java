package dev.trunkline.core.secure;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.registry.DnsNames;
import dev.trunkline.core.security.Crypto;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * Site certificates (docs/protocols/secure.md): X.509 v3 for an Ed25519 site key, signed by the
 * owner key of the registered domain. This class only writes DER; the JDK always parses and verifies it.
 */
public final class SiteCert {
    public static final long MAX_LIFE_MILLIS = 30L * 24 * 3600 * 1000;
    public static final int MAX_BYTES = 2048;
    /** SubjectPublicKeyInfo header of a raw Ed25519 key. */
    private static final byte[] SPKI = HexFormat.of().parseHex("302a300506032b6570032100");
    /** AlgorithmIdentifier: 1.3.101.112. */
    private static final byte[] ED25519 = HexFormat.of().parseHex("300506032b6570");

    private SiteCert() {
    }

    /** What a certificate which verified says. */
    public record Info(String name, byte[] sitePublic, long notBefore, long notAfter) {
    }

    /** A host name, or {@code *.} followed by a registered domain (two labels). */
    public static boolean isSiteName(String name) {
        if (name == null || name.length() > 253) return false;
        if (name.startsWith("*.")) {
            var domain = name.substring(2);
            return DnsNames.isHostName(domain) && domain.split("\\.", -1).length == 2;
        }
        return DnsNames.isHostName(name) && name.indexOf('.') > 0;
    }

    /** The domain whose owner key signs certificates for this name: its last two labels. */
    public static String registeredDomain(String name) {
        var labels = name.split("\\.", -1);
        if (labels.length < 2) throw new NetException("invalid", "not a domain name");
        return labels[labels.length - 2] + "." + labels[labels.length - 1];
    }

    /** Whether a certificate for {@code name} covers {@code host}. A wildcard stands for exactly one label. */
    static boolean covers(String name, String host) {
        if (name.equals(host)) return true;
        if (!name.startsWith("*.") || host.startsWith("*")) return false;
        int dot = host.indexOf('.');
        return dot > 0 && host.substring(dot + 1).equals(name.substring(2));
    }

    public static byte[] issue(byte[] ownerSeed, byte[] sitePublic, String host, long notBefore, long notAfter) {
        if (ownerSeed.length != 32 || sitePublic.length != 32) throw new NetException("invalid", "keys must be 32 bytes");
        if (!isSiteName(host)) throw new NetException("invalid", "not a host name");
        if (notAfter <= notBefore || notAfter - notBefore > MAX_LIFE_MILLIS) {
            throw new NetException("invalid", "a certificate lasts at most 30 days");
        }
        var serial = Crypto.randomBytes(9);
        serial[0] = 1;
        var names = der(0x30, der(0x82, host.getBytes(StandardCharsets.US_ASCII)));
        var san = der(0x30, der(0x06, new byte[] { 0x55, 0x1d, 0x11 }), der(0x04, names));
        var tbs = der(0x30,
                der(0xA0, der(0x02, new byte[] { 2 })),
                der(0x02, serial),
                ED25519,
                name("domain owner"),
                der(0x30, time(notBefore), time(notAfter)),
                name(host.length() > 64 ? host.substring(0, 64) : host),
                join(SPKI, sitePublic),
                der(0xA3, der(0x30, san)));
        var signature = Crypto.ed25519Sign(ownerSeed, tbs);
        return der(0x30, tbs, ED25519, der(0x03, join(new byte[] { 0 }, signature)));
    }

    /** The site public key, or {@code untrusted} / {@code expired}. */
    public static byte[] verify(byte[] der, byte[] ownerPublic, String host, long now) {
        return check(der, ownerPublic, host, now).sitePublic();
    }

    static Info check(byte[] der, byte[] ownerPublic, String host, long now) {
        var certificate = parse(der);
        try {
            certificate.verify(publicKey(ownerPublic));
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new NetException("untrusted", "not signed by the owner of the domain");
        }
        var info = describe(certificate);
        if (host == null || !covers(info.name(), host)) throw new NetException("untrusted", "certificate is for another host");
        if (info.notAfter() - info.notBefore() > MAX_LIFE_MILLIS) {
            throw new NetException("untrusted", "certificate lasts too long");
        }
        if (now < info.notBefore() || now > info.notAfter()) throw new NetException("expired", "certificate is out of date");
        return info;
    }

    /** What a certificate says, without trusting it. */
    public static Info read(byte[] der) {
        return describe(parse(der));
    }

    static X509Certificate parse(byte[] der) {
        if (der == null || der.length == 0 || der.length > MAX_BYTES) throw new NetException("untrusted", "not a certificate");
        try {
            var in = new ByteArrayInputStream(der);
            var certificate = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
            // Nothing may follow it, and it must be DER, not PEM.
            if (!Arrays.equals(certificate.getEncoded(), der)) throw new NetException("untrusted", "not a certificate");
            return certificate;
        } catch (CertificateException | RuntimeException e) {
            if (e instanceof NetException n) throw n;
            throw new NetException("untrusted", "not a certificate");
        }
    }

    private static Info describe(X509Certificate certificate) {
        try {
            var names = certificate.getSubjectAlternativeNames();
            if (names == null || names.size() != 1) throw new NetException("untrusted", "certificate names no host");
            var entry = names.iterator().next();
            if (!Integer.valueOf(2).equals(entry.get(0)) || !(entry.get(1) instanceof String name) || !isSiteName(name)) {
                throw new NetException("untrusted", "certificate names no host");
            }
            var key = certificate.getPublicKey().getEncoded();
            if (key.length != SPKI.length + 32 || !Arrays.equals(key, 0, SPKI.length, SPKI, 0, SPKI.length)) {
                throw new NetException("untrusted", "not an Ed25519 key");
            }
            return new Info(name, Arrays.copyOfRange(key, SPKI.length, key.length),
                    certificate.getNotBefore().getTime(), certificate.getNotAfter().getTime());
        } catch (CertificateException e) {
            throw new NetException("untrusted", "not a certificate");
        }
    }

    static PublicKey publicKey(byte[] raw) throws GeneralSecurityException {
        if (raw == null || raw.length != 32) throw new GeneralSecurityException("public key must be 32 bytes");
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(join(SPKI, raw)));
    }

    // ---- DER ----

    private static byte[] join(byte[]... parts) {
        var out = new ByteArrayOutputStream();
        for (var part : parts) out.writeBytes(part);
        return out.toByteArray();
    }

    private static byte[] der(int tag, byte[]... content) {
        var body = join(content);
        var out = new ByteArrayOutputStream();
        out.write(tag);
        if (body.length < 128) {
            out.write(body.length);
        } else if (body.length < 256) {
            out.write(0x81);
            out.write(body.length);
        } else {
            out.write(0x82);
            out.write(body.length >> 8);
            out.write(body.length);
        }
        out.writeBytes(body);
        return out.toByteArray();
    }

    private static byte[] name(String commonName) {
        var attribute = der(0x30, der(0x06, new byte[] { 0x55, 0x04, 0x03 }),
                der(0x0C, commonName.getBytes(StandardCharsets.UTF_8)));
        return der(0x30, der(0x31, attribute));
    }

    /** UTCTime before 2050, GeneralizedTime after, in whole seconds. */
    private static byte[] time(long millis) {
        var time = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC);
        int year = time.getYear();
        if (year < 1950 || year > 9999) throw new NetException("invalid", "time out of range");
        boolean utc = year < 2050;
        var text = DateTimeFormatter.ofPattern(utc ? "yyMMddHHmmss'Z'" : "yyyyMMddHHmmss'Z'").format(time);
        return der(utc ? 0x17 : 0x18, text.getBytes(StandardCharsets.US_ASCII));
    }
}
