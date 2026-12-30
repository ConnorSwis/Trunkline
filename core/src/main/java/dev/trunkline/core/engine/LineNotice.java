package dev.trunkline.core.engine;

import dev.trunkline.core.addr.DeviceId;

/** A change at a router: {@code kind} is "line", "link" or "route". */
public record LineNotice(DeviceId router, String kind, String subject, String detail) {
}
