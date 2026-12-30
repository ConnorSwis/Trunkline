package dev.trunkline.mod.device;

import java.util.UUID;

/** A block entity whose device keeps its state: every device block entity of the mod. */
public interface DeviceHolder {
    /** Null until the device first needs an id. Saved with the block entity as {@code device}, never sent. */
    UUID deviceId();

    void setDeviceId(UUID id);

    /** Set once this block entity has been parked on its way out; not saved. */
    boolean deviceParked();

    void setDeviceParked(boolean parked);

    UUID owner();

    void setOwner(UUID owner);
}
