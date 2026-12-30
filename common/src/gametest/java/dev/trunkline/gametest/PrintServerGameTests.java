package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.mod.ModContent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;

/**
 * examples/print as its README says, with a real printer: a computer prints over the network with the mod's 'lpr'.
 */
public final class PrintServerGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 2);
    private static final BlockPos SERVER = new BlockPos(1, 2, 3);
    private static final BlockPos PRINTER = SERVER.above();
    private static final BlockPos CLIENT = new BlockPos(5, 2, 3);

    private static final String SERVER_PROGRAM = """
            local ok, problem = pcall(function()
              local net = require('trunkline.net')
              repeat sleep(0.5) until net.localAddress()
              fs.copy('/rom/trunkline-test/print', '/pkg/print')
              assert(shell.run('/pkg/print/printd.lua', 'name', 'Office', 'printer'), 'name')
              assert(shell.run('service', 'enable', 'printd', '/pkg/print/printd.lua'), 'enable')
              local function printing()
                for _, socket in ipairs(trunkline.sockets()) do
                  if socket.state == 'listening' then return true end
                end
              end
              repeat sleep(0.5) until printing()
              local file = fs.open('/address', 'w')
              file.write(net.localAddress())
              file.close()
            end)
            if not ok then os.setComputerLabel('E') local f = fs.open('/why', 'w') f.write(tostring(problem)) f.close() end
            """;

    private static final String CLIENT_PROGRAM = """
            local function capture(...)
              local old = term.current()
              local win = window.create(old, 1, 1, 51, 60, false)
              term.redirect(win)
              shell.run(...)
              term.redirect(old)
              local lines = {}
              for y = 1, 60 do lines[#lines + 1] = (win.getLine(y):gsub('%s+$', '')) end
              return table.concat(lines, '\\n')
            end
            local ok, problem = pcall(function()
              local net = require('trunkline.net')
              repeat sleep(0.5) until net.localAddress()
              local file = fs.open('/note.txt', 'w')
              file.write('Hello from the other side of the router')
              file.close()
              local out = capture('lpr', 'ADDRESS', 'note.txt')
              local job = assert(out:match('Queued as (%x+)'), out)
              local deadline = os.clock() + 60
              repeat
                sleep(1)
                out = capture('lpr', 'job', 'ADDRESS', job)
                assert(os.clock() < deadline, out)
              until out:find('Printed 1 of 1', 1, true)
              os.setComputerLabel('printed')
              out = capture('lpr', 'status', 'ADDRESS')
              assert(out:find('Office printer', 1, true), out)
            end)
            if not ok then
              local f = fs.open('/why', 'w') f.write(tostring(problem)) f.close()
              os.setComputerLabel('E')
            end
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 4 * LuaPacing.TIMEOUT_TICKS, batch = "print_example")
    public void theExamplePrintServerPrints(GameTestHelper helper) {
        var owner = Players.join(helper, "print-owner", new BlockPos(1, 2, 1));
        owner.setGameMode(GameType.SURVIVAL);
        Devices.place(helper, ROUTER, ModContent.ROUTER, owner);
        for (var cable : new BlockPos[] {ROUTER.west(), ROUTER.east()}) helper.setBlock(cable, ModContent.COPPER_CABLE);
        var serverNic = SERVER.north();
        var clientNic = CLIENT.north();
        helper.setBlock(serverNic, ModContent.NETWORK_INTERFACE);
        helper.setBlock(clientNic, ModContent.NETWORK_INTERFACE);
        helper.setBlock(PRINTER, BuiltInRegistries.BLOCK.get(ResourceLocation.parse("computercraft:printer")));
        var printer = (Container) helper.getLevel().getBlockEntity(helper.absolutePos(PRINTER));
        printer.setItem(0, new ItemStack(Items.BLACK_DYE, 2));
        printer.setItem(1, new ItemStack(Items.PAPER, 8));
        var server = TestComputers.boot(helper, SERVER, "computer_advanced", SERVER_PROGRAM);
        var client = new int[1];
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(
                        !TestComputers.read(helper, server, "address").isEmpty(),
                        "printd is not listening " + TestComputers.read(helper, server, "why"))))
                .thenExecute(() -> client[0] = TestComputers.boot(helper, CLIENT, "computer_normal",
                        CLIENT_PROGRAM.replace("ADDRESS", TestComputers.read(helper, server, "address"))))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, CLIENT);
                    helper.assertTrue(label.equals("printed"), "client at '" + label + "' "
                            + TestComputers.read(helper, client[0], "why"));
                }))
                .thenExecute(() -> {
                    var pages = 0;
                    for (int slot = 0; slot < printer.getContainerSize(); slot++) {
                        if (BuiltInRegistries.ITEM.getKey(printer.getItem(slot).getItem()).getPath()
                                .equals("printed_page")) pages++;
                    }
                    helper.assertTrue(pages == 1, "pages in the printer: " + pages);
                    owner.leave();
                    printer.clearContent();
                    Network.clear(helper, CLIENT, SERVER, PRINTER, serverNic, clientNic, ROUTER.west(), ROUTER.east(),
                            ROUTER);
                })
                .thenSucceed();
    }
}
