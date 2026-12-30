package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;
import static dev.trunkline.gametest.Network.expectLabel;

import dev.trunkline.mod.ModContent;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** Real computers talking over placed blocks. Programs report through the computer's label. */
public final class NetworkGameTests {
    /** Keeps the label equal to the result of {@code report()}, errors included. */
    private static String loop(String body) {
        return body + "\nwhile true do local ok, r = pcall(report) os.setComputerLabel(tostring(r)) sleep(0.25) end";
    }

    private static String staticAddress(String address) {
        return "while not trunkline.configure('eth0', {mode='static', address='" + address + "/24'}) do sleep(0.1) end\n";
    }

    private static final String PING = """
            local function ping(address)
              local id, code = trunkline.ping(address)
              if not id then return 'down:' .. code end
              while true do
                local _, got, ok, result = os.pullEvent('trunkline_ping')
                if got == id then return ok and 'up' or 'down:' .. result end
              end
            end
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void peripheralAttachGivesAndTakesAnInterface(GameTestHelper helper) {
        var computer = new BlockPos(1, 2, 1);
        var nic = new BlockPos(2, 2, 1);
        helper.setBlock(nic, ModContent.NETWORK_INTERFACE);
        TestComputers.boot(helper, computer, loop("""
                local function report()
                  local found = peripheral.find('trunkline_nic')
                  local eth = trunkline.interfaces().eth0
                  if not found then return eth and 'interface left over' or 'none' end
                  if not eth then return 'no interface' end
                  local status = found.info()
                  assert(status.deviceId == eth.deviceId, 'device id differs')
                  assert(status.computer == os.getComputerID() and status.interface == 'eth0', 'status')
                  assert(status.counters.rxPackets == 0, 'counters')
                  local steps = found.diagnose()
                  assert(steps[1].check == 'device' and steps[1].ok, 'diagnose')
                  assert(eth.kind == 'wired' and status.linked == false, 'kind or link')
                  return 'attached ' .. eth.deviceId
                end"""));
        var id = Network.engine(helper).deviceId(Network.pos(helper, nic));

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> expectLabel(helper, computer, "attached " + id)))
                .thenExecute(() -> helper.destroyBlock(nic))
                .thenWaitUntil(LuaPacing.paced(() -> expectLabel(helper, computer, "none")))
                .thenExecute(() -> Network.clear(helper, computer))
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void cableCarriesTrafficUntilItIsBroken(GameTestHelper helper) {
        var left = new BlockPos(0, 2, 1);
        var leftNic = new BlockPos(1, 2, 1);
        var first = new BlockPos(2, 2, 1);
        var hub = new BlockPos(3, 2, 1);
        var second = new BlockPos(4, 2, 1);
        var rightNic = new BlockPos(5, 2, 1);
        var right = new BlockPos(6, 2, 1);
        helper.setBlock(leftNic, ModContent.NETWORK_INTERFACE);
        helper.setBlock(first, ModContent.COPPER_CABLE);
        helper.setBlock(hub, ModContent.NETWORK_SWITCH);
        helper.setBlock(second, ModContent.COPPER_CABLE);
        helper.setBlock(rightNic, ModContent.NETWORK_INTERFACE);
        TestComputers.boot(helper, left, staticAddress("10.9.0.1"));
        TestComputers.boot(helper, right, staticAddress("10.9.0.2") + PING
                + loop("local function report() return ping('10.9.0.1') end"));

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> expectLabel(helper, right, "up")))
                .thenExecute(() -> helper.destroyBlock(second))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, right);
                    helper.assertTrue(label.startsWith("down:"), "still '" + label + "'");
                }))
                .thenExecute(() -> helper.setBlock(second, ModContent.COPPER_CABLE))
                .thenWaitUntil(LuaPacing.paced(() -> expectLabel(helper, right, "up")))
                .thenExecute(() -> Network.clear(helper, left, leftNic, first, hub, second, rightNic, right))
                .thenSucceed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void routerServesAddressesAndItsPeripheralIsLocked(GameTestHelper helper) {
        var left = new BlockPos(0, 2, 1);
        var leftNic = new BlockPos(1, 2, 1);
        var leftCable = new BlockPos(2, 2, 1);
        var registry = new BlockPos(2, 3, 1);
        var router = new BlockPos(3, 2, 1);
        var rightCable = new BlockPos(4, 2, 1);
        var rightNic = new BlockPos(5, 2, 1);
        var right = new BlockPos(6, 2, 1);
        var admin = new BlockPos(3, 3, 1);
        helper.setBlock(router, ModContent.ROUTER);
        helper.setBlock(leftCable, ModContent.FIBER_CABLE);
        helper.setBlock(rightCable, ModContent.COPPER_CABLE);
        helper.setBlock(registry, ModContent.REGISTRY_NODE);
        helper.setBlock(leftNic, ModContent.NETWORK_INTERFACE);
        helper.setBlock(rightNic, ModContent.NETWORK_INTERFACE);
        Devices.plainRouter(helper, router);
        var server = helper.getLevel().getServer();
        var at = helper.absolutePos(router);
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                "trunkline password set " + at.getX() + " " + at.getY() + " " + at.getZ() + " open sesame");

        // Reports the leased address once the registry answers from it.
        TestComputers.boot(helper, left, PING + loop("""
                local function report()
                  local eth = trunkline.interfaces().eth0
                  if not (eth and eth.address) then return 'waiting' end
                  assert(eth.mode == 'dhcp' and eth.gateway, 'not leased')
                  local result = ping('10.255.0.53')
                  return result == 'up' and eth.address or result
                end"""));

        var address = new String[1];
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    address[0] = TestComputers.label(helper, left);
                    helper.assertTrue(address[0].startsWith("10."), "left says '" + address[0] + "'");
                }))
                .thenExecute(() -> TestComputers.boot(helper, right,
                        PING + loop("local function report() return ping('" + address[0] + "') end")))
                .thenWaitUntil(LuaPacing.paced(() -> expectLabel(helper, right, "up")))
                .thenExecute(() -> TestComputers.boot(helper, admin, """
                        local ok, err = pcall(function()
                          local r = peripheral.find('trunkline_router')
                          local function code(...) local result, c = ... assert(result == nil, 'allowed') return c end
                          assert(code(r.setRules({firewall = {}})) == 'denied', 'changed while locked')
                          assert(code(r.setRoute('10.50.0.0/16', {via = '10.0.0.9'})) == 'denied', 'route while locked')
                          assert(code(r.unlock('wrong')) == 'denied', 'wrong password')
                          assert(r.unlock('open sesame'))
                          assert(r.setRoute('10.50.0.0/16', {via = '10.0.0.9', metric = 5}))
                          local static
                          for _, route in ipairs(r.routes()) do
                            if route.source == 'static' then static = route end
                          end
                          assert(static.prefix == '10.50.0.0/16' and static.metric == 5, 'route')
                          assert(r.setRoute('10.50.0.0/16', false))
                          assert(r.setPort('west', {dns = {'10.255.0.53'}}))
                          local west
                          for _, p in ipairs(r.ports()) do if p.side == 'west' then west = p end end
                          assert(west.linked and west.dhcp and west.dns[1] == '10.255.0.53' and west.address, 'port')
                          assert(code(r.setPort('sideways', {})) == 'invalid', 'bad side')
                          local leases = 0
                          for _, d in ipairs(r.devices().devices) do
                            if d.lease then leases = leases + 1 end
                          end
                          assert(leases == 2, 'leases ' .. leases)
                          assert(#r.neighbours() == 0, 'neighbours')
                          assert(r.info().counters.rxPackets > 0, 'counters')
                          assert(r.setRules({firewall = {{action = 'deny', proto = 'icmp'}}}))
                          assert(r.rules().firewall[1].proto == 'icmp', 'rule')
                        end)
                        os.setComputerLabel(ok and 'configured' or tostring(err))
                        """))
                .thenWaitUntil(LuaPacing.paced(() -> expectLabel(helper, admin, "configured")))
                .thenWaitUntil(LuaPacing.paced(() -> expectLabel(helper, right, "down:firewall")))
                .thenExecute(() -> Network.clear(helper, left, leftNic, leftCable, registry, router, rightCable,
                        rightNic, right, admin))
                .thenSucceed();
    }

    /** Changes with a request id in a loop are slowed down, but a request which was applied before is still answered. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void requestsAreLimitedButARetryIsAnswered(GameTestHelper helper) {
        var router = new BlockPos(3, 2, 1);
        var admin = new BlockPos(3, 3, 1);
        helper.setBlock(router, ModContent.ROUTER);
        var server = helper.getLevel().getServer();
        var at = helper.absolutePos(router);
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                "trunkline password set " + at.getX() + " " + at.getY() + " " + at.getZ() + " open sesame");
        TestComputers.boot(helper, admin, """
                local ok, err = pcall(function()
                  local r = peripheral.find('trunkline_router')
                  assert(r.unlock('open sesame'))
                  local function extend(n)
                    return r.setDevice('02:00:00:00:00:77', {addBytes = 1}, {requestId = 'op' .. n})
                  end
                  local taken, refused = 0
                  while taken < 500 and not refused do
                    local answer, code = extend(taken + 1)
                    if answer then taken = taken + 1 else refused = code end
                  end
                  assert(refused == 'rate_limited' and taken >= 64, taken .. ' then ' .. tostring(refused))
                  local again, code = extend(1)
                  assert(again and again.repeated == true and again.bytes == 1, 'retry answered ' .. tostring(code))
                end)
                os.setComputerLabel(ok and 'limited' or tostring(err))
                """);

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> expectLabel(helper, admin, "limited")))
                .thenExecute(() -> Network.clear(helper, router, admin))
                .thenSucceed();
    }
}
