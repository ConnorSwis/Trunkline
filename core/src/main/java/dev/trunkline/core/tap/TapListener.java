package dev.trunkline.core.tap;

/** What a cable tap gives its copies to. */
public interface TapListener {
    void packet(TapPacket packet);
}
