package dev.trunkline.core.router;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.line.LineSession;

/** The provider side of a home router: state none, restricted, active or fault; port -1 when it has none. */
public record Wan(String state, int port, Ip4 address, Ip4 gateway, LineSession line) {
    public static final Wan NONE = new Wan("none", -1, null, null, null);
}
