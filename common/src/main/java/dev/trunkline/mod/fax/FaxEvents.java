package dev.trunkline.mod.fax;

/** The computers attached to a fax machine, as far as they have rights there. Implemented by its peripheral. */
public interface FaxEvents {
    /**
     * Queues {@code event} on every attached computer which has any of the {@code rights} bits of
     * {@link dev.trunkline.mod.DeviceGrants}; the peripheral's name is its first argument.
     */
    void queue(int rights, String event, Object... arguments);
}
