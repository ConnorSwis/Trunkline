package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.relay.NetworkRelayBlockEntity;
import java.nio.charset.StandardCharsets;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;

/**
 * "Computers beside it" on a relay is its owner's permission: the computer beside an owned relay works the sides
 * with no password, not with the switch off, and with a password only after unlock().
 */
public final class RelayRightsGameTests {
    private static final BlockPos RELAY = new BlockPos(3, 2, 3);
    private static final BlockPos COMPUTER = RELAY.west();
    private static final BlockPos POWER = RELAY.east();

    private static final String PROGRAM = """
            local function say(text) os.setComputerLabel(text) end
            local function changed()
              local timer = os.startTimer(3)
              while true do
                local event, id = os.pullEvent()
                if event == 'trunkline_relay' then return true end
                if event == 'timer' and id == timer then return false end
              end
            end
            local function waitFor(file) while not fs.exists(file) do sleep(0.2) end end
            local ok, problem = pcall(function()
              local found = assert(peripheral.find('trunkline_relay'), 'no relay')
              local relays = require('trunkline.relay')
              assert(found.getInput('top') == 0, 'input')
              assert(found.setOutput('left', 7), 'output')
              local wrapped = assert(relays.wrap(peripheral.getName(found)))
              assert(wrapped.output('left') == 7, 'wrapped')
              assert(wrapped.status(), 'status')
              assert(found.info().attached == true, 'attached')
              say('ready')
              assert(changed(), 'no event')
              say('heard')
              waitFor('/off')
              local value, code, why = found.getInput('top')
              assert(value == nil and code == 'denied' and why:find('attached', 1, true), tostring(why))
              assert(found.setOutput('left', 1) == nil, 'set while off')
              say('off')
              assert(not changed(), 'an event while off')
              say('quiet')
              waitFor('/locked')
              value, code = found.getInput('top')
              assert(value == nil and code == 'denied', 'locked: ' .. tostring(value))
              assert(found.unlock('pw'))
              assert(found.getInput('top'), 'unlocked')
              say('done')
            end)
            if not ok then
              local file = fs.open('/why', 'w') file.write(tostring(problem)) file.close()
              say('E')
            end
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 2 * LuaPacing.TIMEOUT_TICKS, batch = "relay_rights")
    public void theSwitchIsTheOwnersPermission(GameTestHelper helper) {
        var owner = Players.join(helper, "relay-owner", new BlockPos(1, 2, 1));
        owner.setGameMode(GameType.SURVIVAL);
        Devices.place(helper, RELAY, ModContent.NETWORK_RELAY, owner);
        var relay = (NetworkRelayBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(RELAY));
        relay.setAttached(true);
        var id = TestComputers.boot(helper, COMPUTER, "computer_normal", PROGRAM);
        Runnable failed = () -> {
            if (TestComputers.label(helper, COMPUTER).equals("E")) {
                throw new AssertionError(TestComputers.read(helper, id, "why"));
            }
        };
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    failed.run();
                    Network.expectLabel(helper, COMPUTER, "ready");
                }))
                .thenExecute(() -> helper.setBlock(POWER, Blocks.REDSTONE_BLOCK))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    failed.run();
                    Network.expectLabel(helper, COMPUTER, "heard");
                }))
                .thenExecute(() -> {
                    relay.setAttached(false);
                    TestComputers.put(helper, id, "off", "1");
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    failed.run();
                    Network.expectLabel(helper, COMPUTER, "off");
                }))
                .thenExecute(() -> helper.setBlock(POWER, Blocks.AIR))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    failed.run();
                    Network.expectLabel(helper, COMPUTER, "quiet");
                }))
                .thenExecute(() -> {
                    relay.setAttached(true);
                    Network.engine(helper).setDevicePassword(Network.pos(helper, RELAY),
                            "pw".getBytes(StandardCharsets.UTF_8));
                    TestComputers.put(helper, id, "locked", "1");
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    failed.run();
                    Network.expectLabel(helper, COMPUTER, "done");
                }))
                .thenExecute(() -> {
                    owner.leave();
                    Network.clear(helper, COMPUTER, RELAY);
                })
                .thenSucceed();
    }
}
