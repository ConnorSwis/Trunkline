package dev.trunkline.mod.cell.web;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.host.HostStack;
import java.util.Random;
import java.util.function.Predicate;

/**
 * The network as {@link NotifyClient} sees it: one HTTPS exchange at a time and the wake port.
 *
 * <p>Owner: webapps.
 */
public interface NotifyTransport {
    /** Where sites send {@code {"v":1,"notify":<link>}}. */
    int WAKE_PORT = 5063;

    interface Call {
        void tick(long now);

        boolean done();

        /** 0 when there is no response. */
        int status();

        byte[] body();

        /** Why it failed, or null. */
        String error();

        void close();
    }

    /**
     * {@code https://host path}; {@code proven} is asked with the SHA-256 of the owner key which the certificate
     * proved, before anything is sent, and false ends the call with {@code new_owner}.
     */
    Call open(String host, String method, String path, byte[] body, int max, Predicate<String> proven);

    /** The next wake datagram, or null. Opens the port when first asked. */
    byte[] wake();

    void close();

    static NotifyTransport of(HostStack host, Random random, OwnerKeys keys) {
        return new OfHost(host, random, keys);
    }

    /** Over a phone's host. */
    final class OfHost implements NotifyTransport {
        private final HostStack host;
        private final Random random;
        private final OwnerKeys keys;
        private int socket = -1;
        private boolean refused;

        OfHost(HostStack host, Random random, OwnerKeys keys) {
            this.host = host;
            this.random = random;
            this.keys = keys;
        }

        @Override
        public Call open(String name, String method, String path, byte[] body, int max, Predicate<String> proven) {
            var fetch = new WebFetch(host, WebUrl.parse("https://" + name + path), method, body,
                    "application/json", null, max, random, keys);
            fetch.onProven(hash -> {
                if (!proven.test(hash)) throw new NetException("new_owner", "the site has a new owner");
                return null;
            });
            return new Call() {
                @Override
                public void tick(long now) {
                    fetch.tick(now);
                }

                @Override
                public boolean done() {
                    return fetch.done();
                }

                @Override
                public int status() {
                    return fetch.response() == null ? 0 : fetch.response().status();
                }

                @Override
                public byte[] body() {
                    return fetch.response() == null ? null : fetch.response().body();
                }

                @Override
                public String error() {
                    return fetch.error();
                }

                @Override
                public void close() {
                    fetch.close();
                }
            };
        }

        @Override
        public byte[] wake() {
            try {
                if (socket < 0) {
                    if (refused) return null;
                    socket = host.datagramOpen(WAKE_PORT).id();
                }
                var datagram = host.datagramReceive(socket);
                return datagram == null ? null : datagram.data();
            } catch (NetException e) {
                // Without the port the slow deadline still asks.
                socket = -1;
                refused = true;
                return null;
            }
        }

        @Override
        public void close() {
            if (socket >= 0) {
                try {
                    host.close(socket);
                } catch (NetException e) {
                    // Already gone with the host.
                }
            }
            socket = -1;
            refused = false;
        }
    }
}
