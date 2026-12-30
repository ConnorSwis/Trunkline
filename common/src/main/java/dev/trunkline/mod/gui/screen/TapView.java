package dev.trunkline.mod.gui.screen;

import net.minecraft.core.BlockPos;

/**
 * A cable tap. {@code enabled} is the server's setting; {@code proto}, {@code host} and {@code port} are the filter
 * ("" or 0 is anything). Without {@code manage} only the health and the name are told.
 */
public record TapView(BlockPos pos, boolean manage, int revision, Health health, String name, boolean enabled,
        boolean running, String proto, String host, int port, long seen, long copied, long dropped, int queued,
        boolean passwordSet, String deviceId, String address) implements ScreenView {
}
