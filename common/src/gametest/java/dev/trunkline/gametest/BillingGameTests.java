package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;
import static dev.trunkline.gametest.Network.expectLabel;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** Operations, events and the ledger on a placed computer which restarts in the middle of handing something over. */
public final class BillingGameTests {
    private static final String STARTUP = """
            local ops = require('trunkline.ops')
            local events = require('trunkline.events')
            local ledger = require('biz.ledger')
            require('biz.events')
            local function given()
              local file = fs.open('/given', 'r')
              if not file then return 0 end
              local n = tonumber(file.readAll()) or 0
              file.close()
              return n
            end
            local first = not fs.exists('/started')
            if first then fs.open('/started', 'w').close() end
            local ok, problem = pcall(function()
              local books = ledger.open('/srv/books')
              assert(books:post('in', 'cash', 'alex', 9, 'deposit'))
              assert(books:post('order-shop-ab', 'alex', 'shop', 5, 'Order',
                { expires = math.floor(os.epoch('utc') / 1000) + 600 }))
              local journal = events.open({ dir = '/srv/events', src = 'test' })
              if first then assert(journal:emit('payment.settled', { ref = 'ab', amount = 5 })) end
              assert(ops.open('/srv/ops'):run('order:ab', 'order', { ref = 'ab' }, {
                apply = function()
                  local file = fs.open('/given', 'w')
                  file.write(tostring(given() + 1))
                  file.close()
                  -- Stop here: handed over, not yet noted.
                  if first then os.reboot() end
                  return true
                end,
                verify = function() return given() > 0 and 'done' or 'not_done' end,
              }))
              local list = journal:since(0)
              os.setComputerLabel(('given %d balance %d events %d'):format(given(), books:balance('alex'), #list))
            end)
            if not ok then os.setComputerLabel(tostring(problem)) end
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void aRestartNeitherChargesNorHandsOverTwice(GameTestHelper helper) {
        var computer = new BlockPos(1, 2, 1);
        TestComputers.boot(helper, computer, STARTUP);
        LuaPacing.succeedWhen(helper, () -> expectLabel(helper, computer, "given 1 balance 4 events 1"));
    }
}
