package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.GameType;

/**
 * examples/netadmin beside somebody's router with no right and no password: it says what is not allowed, and neither
 * fails nor tells of an open firewall which it could not read.
 */
public final class NetadminRightsGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 3);

    private static final String PROGRAM = """
            local function capture(...)
              local old = term.current()
              local win = window.create(old, 1, 1, 80, 100, false)
              term.redirect(win)
              local ran = shell.run(...)
              term.redirect(old)
              local lines = {}
              for y = 1, 100 do lines[#lines + 1] = (win.getLine(y):gsub('%s+$', '')) end
              local text = table.concat(lines, '\\n')
              assert(ran, text)
              return text
            end
            local ok, problem = pcall(function()
              fs.copy('/rom/trunkline-test/netadmin', '/pkg/netadmin')
              local router = capture('/pkg/netadmin/netadmin.lua', 'router')
              assert(router:find('not allowed yet', 1, true), router)
              assert(not router:find('everything allowed', 1, true), router)
              local traffic = capture('/pkg/netadmin/netadmin.lua', 'traffic')
              assert(traffic:find('not allowed yet', 1, true), traffic)
            end)
            local file = fs.open('/why', 'w') file.write(ok and '' or tostring(problem)) file.close()
            os.setComputerLabel(ok and 'done' or 'E')
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS, batch = "netadmin_rights")
    public void netadminBesideAStrangersRouterSaysWhatIsNotAllowed(GameTestHelper helper) {
        var owner = Players.join(helper, "netadmin-owner", new BlockPos(1, 2, 1));
        owner.setGameMode(GameType.SURVIVAL);
        Devices.place(helper, ROUTER, ModContent.ROUTER, owner);
        // A cable, so that a port is up and counted.
        helper.setBlock(ROUTER.east(), ModContent.COPPER_CABLE);
        var id = TestComputers.boot(helper, ROUTER.above(), "computer_normal", PROGRAM);
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    if (TestComputers.label(helper, ROUTER.above()).equals("E")) {
                        throw new AssertionError(TestComputers.read(helper, id, "why"));
                    }
                    Network.expectLabel(helper, ROUTER.above(), "done");
                }))
                .thenExecute(() -> {
                    owner.leave();
                    Network.clear(helper, ROUTER.above(), ROUTER.east(), ROUTER);
                })
                .thenSucceed();
    }
}
