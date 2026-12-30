package dev.trunkline.mod.diag;

import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.Face;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;

/** The radio figures shown to players, worked out the way the network does it. */
public final class Radio {
    private Radio() {
    }

    public static int masts(NetEngine engine, NodePos tower) {
        int masts = 0;
        var pos = tower.offset(Face.UP);
        while (masts < engine.limits().maxMasts) {
            var node = engine.node(pos);
            if (node == null || node.kind() != NodeKind.TOWER_MAST) break;
            masts++;
            pos = pos.offset(Face.UP);
        }
        return masts;
    }

    /** The range in blocks of an access point or tower. */
    public static int range(NetEngine engine, NodeSpec base) {
        var limits = engine.limits();
        if (!base.attribute("range").isEmpty()) {
            try {
                return Math.clamp(Integer.parseInt(base.attribute("range")), 1, 4096);
            } catch (NumberFormatException e) {
                // as in the network: an unusable value means the normal range
            }
        }
        if (base.kind() == NodeKind.ACCESS_POINT) return limits.apRange;
        return limits.towerRange + masts(engine, base.pos()) * limits.mastRange;
    }
}
