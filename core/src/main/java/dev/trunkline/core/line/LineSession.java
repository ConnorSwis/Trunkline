package dev.trunkline.core.line;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;

/**
 * One customer attached to an access router. {@code kind} is "terminal" or "mobile"; {@code line} is
 * {@code t:<terminal>} or {@code m:<device>}; {@code customer} is the home router, or the mobile device. The id is
 * new for every attachment.
 */
public record LineSession(String id, String line, String kind, DeviceId access, int port, DeviceId customer,
        Ip4 address, long sinceTick) {
}
