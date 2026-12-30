package dev.trunkline.core.phone;

import dev.trunkline.core.addr.Ip4;

/**
 * Receives the fax datagrams ({@code FAX}, {@code RECEIPT}, and responses to them) which arrive at a phone's
 * signalling port. Called after the engine lock is released, possibly from any thread.
 */
@FunctionalInterface
public interface FaxListener {
    void receive(Ip4 from, int port, byte[] data);
}
