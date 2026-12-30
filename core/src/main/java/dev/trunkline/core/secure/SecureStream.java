package dev.trunkline.core.secure;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.security.Crypto;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIMatcher;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * One end of a TLS 1.3 conversation over two byte queues: no sockets, no threads, never blocks. The owner feeds
 * what arrived with {@link #feed}, sends what {@link #peekOutput} holds, and reads and writes plain data. Not
 * thread safe.
 */
public final class SecureStream {
    public enum State {
        HANDSHAKING, OPEN, CLOSED
    }

    /** Plain data held before the program reads it, and protected data held before the network takes it. */
    private static final int LIMIT = 32 * 1024;
    private static final int WRITE_CHUNK = 16 * 1024;
    private static final byte[] PKCS8 = HexFormat.of().parseHex("302e020100300506032b657004220420");
    /** Certificates one accepting end can choose from. */
    public static final int MAX_CERTIFICATES = 32;

    private final SSLEngine engine;
    private final ByteBuffer netIn;
    private final ByteBuffer netOut;
    private final ByteBuffer appIn;
    private final Bytes output = new Bytes();
    private final Bytes input = new Bytes();
    private State state = State.HANDSHAKING;
    private String error;
    private String errorMessage;
    /** Why the certificate was refused, set by the trust manager. */
    private NetException refused;
    private boolean inboundClosed;
    private boolean ended;
    private String endCode;
    /** Accepting end only: the name the client asked for (SNI), or null. */
    private volatile String requested;

    private SecureStream(boolean client, String host, KeyManager[] keys, TrustManager trust) {
        try {
            // A context of its own: no session is ever resumed, so every certificate is checked.
            var context = SSLContext.getInstance("TLSv1.3");
            context.init(keys, new TrustManager[] { trust }, null);
            engine = context.createSSLEngine();
            engine.setUseClientMode(client);
            var parameters = engine.getSSLParameters();
            parameters.setProtocols(new String[] { "TLSv1.3" });
            if (client) parameters.setServerNames(List.of(new SNIHostName(host)));
            // Always accepts: it only notes the name, which the key manager chooses the certificate by.
            else parameters.setSNIMatchers(List.of(new SNIMatcher(0) {
                @Override
                public boolean matches(SNIServerName name) {
                    if (name instanceof SNIHostName asked) requested = asked.getAsciiName().toLowerCase(Locale.ROOT);
                    return true;
                }
            }));
            engine.setSSLParameters(parameters);
            engine.beginHandshake();
        } catch (GeneralSecurityException | SSLException | IllegalArgumentException e) {
            throw new NetException("tls_failed", "cannot start a secure connection");
        }
        int packet = engine.getSession().getPacketBufferSize();
        netIn = ByteBuffer.allocate(packet * 2);
        netOut = ByteBuffer.allocate(packet);
        appIn = ByteBuffer.allocate(engine.getSession().getApplicationBufferSize());
        process();
    }

    /** The end which connected: accepts only a certificate for {@code host} signed by {@code ownerPublic}. */
    public static SecureStream client(String host, byte[] ownerPublic) {
        if (!SiteCert.isSiteName(host) || host.startsWith("*")) throw new NetException("invalid", "not a host name");
        if (ownerPublic.length != 32) throw new NetException("invalid", "owner key must be 32 bytes");
        var owner = ownerPublic.clone();
        var holder = new SecureStream[1];
        var trust = new Trust(chain -> {
            try {
                if (chain == null || chain.length == 0) throw new NetException("untrusted", "no certificate");
                SiteCert.check(chain[0].getEncoded(), owner, host, System.currentTimeMillis());
            } catch (NetException e) {
                holder[0].refused = e;
                throw new CertificateException(e.getMessage());
            }
        });
        holder[0] = new SecureStream(true, host, null, trust);
        return holder[0];
    }

    /**
     * The end which accepted. {@code der} is one certificate and {@code siteSeed} the seed of its site key, or, to
     * choose by the name the client asks for, up to {@link #MAX_CERTIFICATES} certificates one after another and
     * their seeds of 32 bytes in the same order.
     */
    public static SecureStream server(byte[] der, byte[] siteSeed) {
        if (siteSeed.length == 0 || siteSeed.length % 32 != 0 || siteSeed.length > MAX_CERTIFICATES * 32) {
            throw new NetException("invalid", "private key must be 32 bytes");
        }
        int count = siteSeed.length / 32;
        var certificates = count == 1 ? List.of(der) : split(der, count);
        var sites = new ArrayList<Site>(count);
        for (int i = 0; i < count; i++) {
            var one = certificates.get(i);
            var certificate = SiteCert.parse(one);
            var info = SiteCert.read(one);
            sites.add(new Site(info.name(), info.sitePublic(), certificate,
                    Arrays.copyOfRange(siteSeed, i * 32, i * 32 + 32)));
        }
        var keys = new SiteKeys(sites);
        // With one certificate a wrong key is told at once; with several, only the chosen one is opened.
        if (count == 1 && keys.key(0) == null) throw new NetException("invalid", "key does not belong to the certificate");
        var refuseClients = new Trust(chain -> {
            throw new CertificateException("client certificates are not used");
        });
        var stream = new SecureStream(false, null, new KeyManager[] { keys }, refuseClients);
        keys.stream = stream;
        return stream;
    }

    /** DER certificates placed one after another: each says its own length. */
    private static List<byte[]> split(byte[] all, int count) {
        var out = new ArrayList<byte[]>(count);
        int at = 0;
        for (int i = 0; i < count; i++) {
            if (at + 2 > all.length || all[at] != 0x30) throw new NetException("untrusted", "not a certificate");
            int length = all[at + 1] & 255;
            int header = 2;
            if (length > 127) {
                int bytes = length & 127;
                if (bytes < 1 || bytes > 2 || at + 2 + bytes > all.length) {
                    throw new NetException("untrusted", "not a certificate");
                }
                length = 0;
                for (int b = 0; b < bytes; b++) length = length << 8 | all[at + 2 + b] & 255;
                header += bytes;
            }
            if (at + header + length > all.length) throw new NetException("untrusted", "not a certificate");
            out.add(Arrays.copyOfRange(all, at, at + header + length));
            at += header + length;
        }
        if (at != all.length) throw new NetException("untrusted", "not a certificate");
        return out;
    }

    /** The name the client asked for, or null: on the accepting end, once its hello has arrived. */
    public String serverName() {
        return requested;
    }

    public State state() {
        return state;
    }

    /** Null unless the stream failed: {@code untrusted}, {@code expired}, {@code tls_failed} or a network code. */
    public String error() {
        return error;
    }

    public String errorMessage() {
        return errorMessage;
    }

    /** The peer said it has nothing more to send: all its data is here. */
    public boolean inboundClosed() {
        return inboundClosed;
    }

    // ---- the network side ----

    /** How many bytes {@link #feed} can take now. */
    public int networkRoom() {
        return error == null && !inboundClosed ? netIn.remaining() : 0;
    }

    public void feed(byte[] data) {
        if (data.length > netIn.remaining()) throw new IllegalArgumentException("more than networkRoom()");
        netIn.put(data);
        process();
    }

    /** The network will deliver nothing more. Without a goodbye from the peer this is a failure. */
    public void endOfInput(String code) {
        ended = true;
        endCode = code;
        process();
    }

    public int outputSize() {
        return output.size;
    }

    /** The next bytes to send, at most {@code max}; they stay until {@link #consumeOutput}. */
    public byte[] peekOutput(int max) {
        return output.peek(max);
    }

    public void consumeOutput(int count) {
        output.discard(count);
    }

    // ---- the program side ----

    public int available() {
        return input.size;
    }

    /** Up to {@code max} bytes of plain data, or null when none is buffered. */
    public byte[] read(int max) {
        if (input.size == 0) return null;
        var out = input.peek(max);
        input.discard(out.length);
        process();
        return out;
    }

    public boolean writable() {
        return state == State.OPEN && !engine.isOutboundDone() && output.size < LIMIT;
    }

    /** How many bytes were taken: 0 while handshaking or while too much waits for the network. */
    public int write(byte[] data) {
        if (!writable()) return 0;
        var plain = ByteBuffer.wrap(data, 0, Math.min(data.length, WRITE_CHUNK));
        try {
            while (plain.hasRemaining()) {
                int before = plain.position();
                if (!wrap(plain) || plain.position() == before) break;
            }
            process();
        } catch (SSLException | RuntimeException e) {
            failed(e);
        }
        return plain.position();
    }

    /** Says goodbye: nothing more will be written, but the peer can still send. */
    public void closeOutput() {
        if (state == State.OPEN && !engine.isOutboundDone()) {
            engine.closeOutbound();
            process();
        }
    }

    public void fail(String code, String message) {
        if (error != null) return;
        error = code;
        errorMessage = message;
        state = State.CLOSED;
    }

    // ---- the machine ----

    private void failed(Exception e) {
        fail(refused != null ? refused.code : "tls_failed",
                refused != null ? refused.getMessage() : "the secure connection failed");
        // Let the peer know with the alert which is now waiting.
        try {
            for (int i = 0; i < 4 && wrap(ByteBuffer.allocate(0)); i++) {
                if (engine.isOutboundDone()) break;
            }
        } catch (SSLException | RuntimeException ignored) {
            // There is nothing to tell them.
        }
    }

    /** One wrap; true if it produced or consumed something. */
    private boolean wrap(ByteBuffer plain) throws SSLException {
        netOut.clear();
        var result = engine.wrap(plain, netOut);
        netOut.flip();
        if (netOut.hasRemaining()) output.add(netOut);
        note(result);
        return result.bytesProduced() > 0 || result.bytesConsumed() > 0;
    }

    private void note(SSLEngineResult result) {
        if (result.getHandshakeStatus() == SSLEngineResult.HandshakeStatus.FINISHED && state == State.HANDSHAKING) {
            state = State.OPEN;
        }
    }

    private void process() {
        if (error != null) return;
        try {
            while (true) {
                switch (engine.getHandshakeStatus()) {
                    case NEED_TASK -> {
                        for (var task = engine.getDelegatedTask(); task != null; task = engine.getDelegatedTask()) task.run();
                        continue;
                    }
                    case NEED_WRAP -> {
                        if (wrap(ByteBuffer.allocate(0))) continue;
                    }
                    default -> {
                        if (unwrap()) continue;
                    }
                }
                break;
            }
        } catch (SSLException | RuntimeException e) {
            failed(e);
            return;
        }
        if (ended && !inboundClosed && !completeRecord()) {
            fail(endCode != null ? endCode : "tls_failed", "the connection ended early");
        }
        if (inboundClosed && engine.isOutboundDone()) state = State.CLOSED;
    }

    /** Whether a whole record waits, held back only because the program has not read. */
    private boolean completeRecord() {
        if (netIn.position() < 5) return false;
        int length = ((netIn.get(3) & 255) << 8) | netIn.get(4) & 255;
        return netIn.position() >= 5 + length;
    }

    private boolean unwrap() throws SSLException {
        if (inboundClosed || netIn.position() == 0 || input.size >= LIMIT) return false;
        netIn.flip();
        appIn.clear();
        SSLEngineResult result;
        try {
            result = engine.unwrap(netIn, appIn);
        } finally {
            netIn.compact();
        }
        appIn.flip();
        if (appIn.hasRemaining()) input.add(appIn);
        note(result);
        if (result.getStatus() == SSLEngineResult.Status.CLOSED) {
            inboundClosed = true;
            if (state == State.HANDSHAKING) throw new SSLException("closed during the handshake");
            return false;
        }
        return result.getStatus() == SSLEngineResult.Status.OK
                && (result.bytesConsumed() > 0 || result.bytesProduced() > 0);
    }

    /** A queue of bytes with no limit of its own: the caller stops producing at {@link #LIMIT}. */
    private static final class Bytes {
        private final ArrayDeque<byte[]> parts = new ArrayDeque<>();
        private int head;
        int size;

        void add(ByteBuffer from) {
            var part = new byte[from.remaining()];
            from.get(part);
            parts.add(part);
            size += part.length;
        }

        byte[] peek(int max) {
            var out = new byte[Math.max(0, Math.min(max, size))];
            int at = 0;
            int skip = head;
            for (var part : parts) {
                if (at == out.length) break;
                int n = Math.min(part.length - skip, out.length - at);
                System.arraycopy(part, skip, out, at, n);
                at += n;
                skip = 0;
            }
            return out;
        }

        void discard(int count) {
            int left = Math.min(count, size);
            size -= left;
            while (left > 0) {
                int n = Math.min(left, parts.peek().length - head);
                head += n;
                left -= n;
                if (head == parts.peek().length) {
                    parts.poll();
                    head = 0;
                }
            }
        }
    }

    private interface Check {
        void check(X509Certificate[] chain) throws CertificateException;
    }

    /** An extended trust manager is used as it is: the JDK adds no rules or roots of its own. */
    private static final class Trust extends X509ExtendedTrustManager {
        private final Check check;

        Trust(Check check) {
            this.check = check;
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            check.check(chain);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            check.check(chain);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            check.check(chain);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            throw new CertificateException("client certificates are not used");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            throw new CertificateException("client certificates are not used");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("client certificates are not used");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    private record Site(String name, byte[] sitePublic, X509Certificate certificate, byte[] seed) {
    }

    /** Picks by the name asked for: the exact certificate, else a wildcard one, else the first. */
    private static final class SiteKeys extends X509ExtendedKeyManager {
        private final List<Site> sites;
        private final PrivateKey[] keys;
        SecureStream stream;

        SiteKeys(List<Site> sites) {
            this.sites = sites;
            this.keys = new PrivateKey[sites.size()];
        }

        /** The private key of a certificate, or null if the seed does not belong to it. */
        PrivateKey key(int index) {
            if (keys[index] != null) return keys[index];
            var site = sites.get(index);
            try {
                var probe = Crypto.randomBytes(32);
                if (!Crypto.ed25519Verify(site.sitePublic(), probe, Crypto.ed25519Sign(site.seed(), probe))) return null;
                var encoded = new byte[PKCS8.length + 32];
                System.arraycopy(PKCS8, 0, encoded, 0, PKCS8.length);
                System.arraycopy(site.seed(), 0, encoded, PKCS8.length, 32);
                keys[index] = KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(encoded));
            } catch (GeneralSecurityException e) {
                return null;
            }
            return keys[index];
        }

        private int chosen() {
            var asked = stream == null ? null : stream.requested;
            if (asked == null) return 0;
            for (int i = 0; i < sites.size(); i++) {
                if (sites.get(i).name().equals(asked)) return i;
            }
            for (int i = 0; i < sites.size(); i++) {
                if (SiteCert.covers(sites.get(i).name(), asked)) return i;
            }
            return 0;
        }

        private String alias(String keyType) {
            if (!keyType.equals("EdDSA") && !keyType.equals("Ed25519")) return null;
            int index = chosen();
            return key(index) == null ? null : "site" + index;
        }

        private static int index(String alias) {
            return Integer.parseInt(alias.substring("site".length()));
        }

        @Override
        public String chooseEngineServerAlias(String keyType, Principal[] issuers, SSLEngine engine) {
            return alias(keyType);
        }

        @Override
        public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
            return alias(keyType);
        }

        @Override
        public String[] getServerAliases(String keyType, Principal[] issuers) {
            var alias = alias(keyType);
            return alias == null ? null : new String[] { alias };
        }

        @Override
        public String[] getClientAliases(String keyType, Principal[] issuers) {
            return null;
        }

        @Override
        public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
            return null;
        }

        @Override
        public X509Certificate[] getCertificateChain(String alias) {
            return new X509Certificate[] { sites.get(index(alias)).certificate() };
        }

        @Override
        public PrivateKey getPrivateKey(String alias) {
            return key(index(alias));
        }
    }
}
