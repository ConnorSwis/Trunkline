package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;

/**
 * What a {@link FaxEndpoint} needs: the telephone it belongs to (signalling goes out from that telephone's
 * port, which is the one its exchange knows) and streams on the same host.
 */
public interface FaxTransport extends PhoneTransport {
    /** The port faxes are received on (docs/protocols/phone.md). */
    int PORT = 5062;

    /** One byte stream. Every method may throw {@link dev.trunkline.core.engine.NetException} once it is broken. */
    interface Stream {
        Ip4 peer();

        /** How many bytes from {@code offset} on were taken; 0 means try again later. */
        int send(byte[] data, int offset);

        /** Null while nothing is waiting. */
        byte[] receive();

        /** Lets go; what was already taken is still sent. */
        void close();
    }

    /** The telephone's number and exchange, or null. */
    PhoneConfig config();

    /** Whether the telephone is registered with its exchange. */
    boolean registered();

    /** Starts listening on {@link #PORT}; false if something else holds it. */
    boolean listen();

    /** The next waiting connection, or null. */
    Stream accept();

    Stream connect(Ip4 address, int port);

    /**
     * Lets {@code peer} connect to {@code port} of this telephone through its home router for {@code ticks}, and
     * returns the port it has to use; {@code port} itself when there is no translation.
     */
    default int expose(Ip4 peer, int port, long ticks) {
        return port;
    }

    /** Ends what {@link #expose} opened; connections already made stay. */
    default void unexpose(Ip4 peer, int port) {
    }

    @Override
    default boolean allowHash(int iterations) {
        return false;
    }

    @Override
    default void changed(PhoneStatus status) {
    }

    /** How many new faxes a minute are taken from one address: what a sender may send. */
    default int receivePerMinute() {
        return 6;
    }
}
