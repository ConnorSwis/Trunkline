package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** Uids and the call record store on a real computer, from the packages in examples/. */
public final class IdentityGameTests {
    private static final BlockPos COMPUTER = new BlockPos(1, 2, 1);

    private static final String PROGRAM = """
            local ok, problem = pcall(function()
              -- Shared accounts and the exchange's call records are packages (examples/), not part of the jar.
              for _, name in ipairs({ "members", "exchange" }) do
                if not fs.exists("/pkg/" .. name) then fs.copy("/rom/trunkline-test/" .. name, "/pkg/" .. name) end
              end
              package.path = "/pkg/members/?.lua;/pkg/exchange/?.lua;" .. package.path
              local members = require("accounts.members")
              local config = members.defaults()
              config.domain, config.host, config.data, config.iterations = "a.craft", "members.a.craft", "/m", 1
              local db = members.open(config)
              assert(db:add({ name = "boss", password = "secret99" }))
              local first = assert(db:add({ name = "ada", password = "secret99" })).uid
              assert(db:remove("ada", "delete"))
              local second = assert(db:add({ name = "ada", password = "secret99" })).uid
              assert(first ~= second, "a uid was given twice")
              local time = 100
              local records = assert(require("pbx.cdr").open("/cdr", { clock = function() return time end }))
              assert(records:introduced("12345678-9abc", "600", "601"))
              local report = { call = "12345678-9abc", from = "600", peer = "601", side = "out",
                state = "answered", talk = 0, held = 0 }
              assert(records:report(report, "600"))
              time = 130
              report.state, report.talk = "ended", 30
              assert(records:report(report, "600"))
              time = 141
              records:tick()
              assert(records:get("12345678-9abc").talkSec == 30, "talk time")
            end)
            os.setComputerLabel(ok and "identity ok" or tostring(problem):sub(1, 200))
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void uidsAndCallRecordsOnARealComputer(GameTestHelper helper) {
        TestComputers.boot(helper, COMPUTER, PROGRAM);

        LuaPacing.succeedWhen(helper, () -> {
            var label = TestComputers.label(helper, COMPUTER);
            helper.assertTrue(label.equals("identity ok"), "label was '" + label + "'");
        });
    }
}
