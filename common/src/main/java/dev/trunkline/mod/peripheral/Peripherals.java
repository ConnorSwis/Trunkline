package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.peripheral.IPeripheral;
import dev.trunkline.mod.block.DeviceBlockEntity;

public final class Peripherals {
    private Peripherals() {
    }

    public static IPeripheral create(DeviceBlockEntity entity) {
        return switch (entity.type()) {
            case NIC -> new NicPeripheral(entity);
            case SWITCH -> new SwitchPeripheral(entity);
            case ROUTER -> new RouterPeripheral(entity);
            case REGISTRY -> new RegistryPeripheral(entity);
            case RACK -> new RackPeripheral(entity);
            case ACCESS_POINT, TOWER -> new RadioPeripheral(entity);
            case BACKBONE -> new BackbonePeripheral(entity);
            case PHONE -> new PhonePeripheral(entity);
            case FAX -> new FaxPeripheral(entity);
            // Their block entities make their own.
            case TAP -> ((dev.trunkline.mod.tap.CableTapBlockEntity) entity).peripheral();
            case RELAY -> ((dev.trunkline.mod.relay.NetworkRelayBlockEntity) entity).peripheral();
            case LOCKER -> new dev.trunkline.mod.locker.LockerPeripheral(
                    (dev.trunkline.mod.locker.LockerBlockEntity) entity);
        };
    }
}
