package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.platform.Platform;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

public final class SmokeGameTests {
    private static final BlockPos COMPUTER = new BlockPos(1, 2, 1);

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void realComputerRunsLuaWithTrunklineLoaded(GameTestHelper helper) {
        helper.assertTrue(Platform.get().isModLoaded("trunkline"), "Trunkline is not loaded");
        TestComputers.boot(helper, COMPUTER, "os.setComputerLabel('booted ' .. os.version())");

        LuaPacing.succeedWhen(helper, () -> {
            var label = TestComputers.label(helper, COMPUTER);
            helper.assertTrue(label.equals("booted CraftOS 1.9"), "label was '" + label + "'");
        });
    }
}
