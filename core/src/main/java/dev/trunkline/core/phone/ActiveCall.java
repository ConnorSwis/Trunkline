package dev.trunkline.core.phone;

import dev.trunkline.core.graph.NodePos;

/**
 * A call that both ends on this server consider ACTIVE with each other: the only thing voice may be relayed
 * for. Audio is allowed only while both parties are {@code consented}; a party is heard only if it is also not
 * muted.
 */
public record ActiveCall(String callId, Party first, Party second) {
    /** {@code phone} is the block of a phone block, or null for a computer's own (pocket) phone. */
    public record Party(int hostId, NodePos phone, boolean consented, boolean muted) {
    }

    public boolean consented() {
        return first.consented() && second.consented();
    }
}
