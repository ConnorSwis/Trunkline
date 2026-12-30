package dev.trunkline.core.fax;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.phone.PhoneConfig;

/** The telephone a fax machine or cellphone faxes through: its signalling port and its exchange. */
public interface FaxLine {
    @FunctionalInterface
    interface Signals {
        /** A {@code FAX} datagram, or an answer to one, which arrived at the telephone's port. Any thread. */
        void receive(Ip4 from, int port, byte[] data);
    }

    /** Hands fax datagrams of this telephone to {@code signals}; null stops. */
    void listen(int hostId, Signals signals);

    /** Sends from the telephone's signalling port. Null, or a Lua error code. */
    String send(int hostId, Ip4 to, int port, byte[] data);

    PhoneConfig config(int hostId);

    boolean registered(int hostId);

    /** The same target as a call would ring: a bare number without an exchange means a telephone nearby. */
    default String nearby(int hostId, String target) {
        return target;
    }
}
