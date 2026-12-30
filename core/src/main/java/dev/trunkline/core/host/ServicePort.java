package dev.trunkline.core.host;

import dev.trunkline.core.addr.Ip4;

/**
 * A datagram port served by Java on a computer or built-in host. It is invisible to programs: they can neither
 * read it nor open the same port. Called with the engine lock held.
 */
@FunctionalInterface
public interface ServicePort {
    void receive(Ip4 from, int port, byte[] data);

    /** A router on the way would not carry a datagram sent from this port to {@code to}. */
    default void refused(Ip4 to, int port, dev.trunkline.core.engine.DropReason reason) {
    }
}
