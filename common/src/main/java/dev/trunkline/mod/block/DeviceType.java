package dev.trunkline.mod.block;

import dev.trunkline.core.graph.NodeKind;

/** The kinds of device block. A null node kind means the block is not part of the network graph. */
public enum DeviceType {
    NIC(NodeKind.NIC, "trunkline_nic"),
    SWITCH(NodeKind.SWITCH, "trunkline_switch"),
    ROUTER(NodeKind.ROUTER, "trunkline_router"),
    REGISTRY(NodeKind.REGISTRY, "trunkline_registry"),
    RACK(null, "trunkline_rack"),
    ACCESS_POINT(NodeKind.ACCESS_POINT, "trunkline_access_point"),
    TOWER(NodeKind.TOWER, "trunkline_tower"),
    BACKBONE(NodeKind.BACKBONE, "trunkline_backbone"),
    PHONE(NodeKind.PHONE, "trunkline_phone"),
    /** On the network a fax machine is a telephone, with a number of its own. */
    FAX(NodeKind.PHONE, "trunkline_fax"),
    LOCKER(NodeKind.LOCKER, "trunkline_locker"),
    TAP(NodeKind.TAP, "trunkline_tap"),
    RELAY(NodeKind.RELAY, "trunkline_relay");

    private final NodeKind kind;
    private final String peripheralType;

    DeviceType(NodeKind kind, String peripheralType) {
        this.kind = kind;
        this.peripheralType = peripheralType;
    }

    public NodeKind kind() {
        return kind;
    }

    public String peripheralType() {
        return peripheralType;
    }
}
