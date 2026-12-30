package dev.trunkline.gametest;

import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;

/** Shortcuts to the running network for GameTests. */
final class Network {
    private Network() {
    }

    static NetworkService service(GameTestHelper helper) {
        var service = NetworkService.current();
        helper.assertTrue(service != null && service.engine() != null, "the network is not running");
        return service;
    }

    static NetEngine engine(GameTestHelper helper) {
        return service(helper).engine();
    }

    static NodePos pos(GameTestHelper helper, BlockPos relative) {
        return Positions.node(helper.getLevel(), helper.absolutePos(relative));
    }

    static NodeSpec node(GameTestHelper helper, BlockPos relative) {
        return engine(helper).node(pos(helper, relative));
    }

    /** Removes the blocks again, so that they do not stay in the saved network of the test world. */
    static void clear(GameTestHelper helper, BlockPos... positions) {
        for (var position : positions) helper.setBlock(position, Blocks.AIR);
    }

    static void expectLabel(GameTestHelper helper, BlockPos computer, String expected) {
        var label = TestComputers.label(helper, computer);
        helper.assertTrue(label.equals(expected), "computer at " + computer + " says '" + label + "', not '" + expected + "'");
    }
}
