package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.engine.BackboneBudget;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.ObjectArguments;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.mod.DeviceGrants;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.fax.FaxBlockEntity;
import dev.trunkline.mod.locker.LockerBlock;
import dev.trunkline.mod.locker.LockerPeripheral;
import dev.trunkline.mod.net.Positions;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.level.ChunkPos;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.gui.Unlocks;
import dev.trunkline.mod.locker.LockerAction;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.locker.LockerContents;
import dev.trunkline.mod.locker.LockerScreens;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;

/**
 * What a program may do with the machines which a screen may: rights without a
 * password, with attached control only and with the password, and the things a locker's computer moves.
 */
public final class MachineProgramGameTests {
    private static final BlockPos AT = new BlockPos(3, 2, 3);
    private static final BlockPos WEST = AT.west();
    private static final BlockPos EAST = AT.east();
    private static final BlockPos BELOW = AT.below();

    private static final String PRELUDE = """
            local function need(code, value, got, why)
              assert(value == nil and got == code, tostring(value) .. " " .. tostring(got) .. " " .. tostring(why))
              return why
            end
            local function say(text) os.setComputerLabel(text) end
            local function run(body)
              local ok, err = pcall(body)
              if not ok then say(tostring(err)) end
            end
            """;

    private static Players.Recorder join(GameTestHelper helper, String name) {
        var player = Players.join(helper, name, new BlockPos(3, 2, 5));
        player.setGameMode(GameType.SURVIVAL);
        return player;
    }

    private static LockerBlockEntity locker(GameTestHelper helper, BlockPos pos) {
        return (LockerBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(pos));
    }

    private static ChestBlockEntity chest(GameTestHelper helper, BlockPos pos) {
        return (ChestBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(pos));
    }

    private static int count(ChestBlockEntity chest, net.minecraft.world.item.Item item) {
        return chest.countItem(item);
    }

    private static void says(GameTestHelper helper, BlockPos pos, String expected) {
        Network.expectLabel(helper, pos, expected);
    }

    /** An action of the locker owner's page, with what it answers. */
    private static void owner(GameTestHelper helper, Players.Recorder player, LockerBlockEntity locker,
            LockerAction action, String expected) {
        var answer = LockerScreens.perform(player, locker, action);
        helper.assertTrue(expected.equals(answer), "expected '" + expected + "', got '" + answer + "'");
    }

    private static void password(GameTestHelper helper, BlockPos pos, String password) {
        Network.engine(helper).setDevicePassword(Network.pos(helper, pos), password.getBytes(StandardCharsets.UTF_8));
    }

    private static void done(GameTestHelper helper, Players.Recorder player, BlockPos... blocks) {
        player.leave();
        for (var pos : blocks) {
            var entity = helper.getLevel().getBlockEntity(helper.absolutePos(pos));
            if (entity instanceof LockerBlockEntity locker) locker.contents().clear();
            if (entity instanceof ChestBlockEntity chest) chest.clearContent();
        }
        Network.clear(helper, blocks);
        helper.succeed();
    }

    private static final String RIGHTS = PRELUDE + """
            run(function()
              local locker = assert(peripheral.find("trunkline_locker"))
              local relay = assert(peripheral.find("trunkline_relay"))
              local backbone = assert(peripheral.find("trunkline_backbone"))
              -- Attached control, no password: nothing of the owner's page.
              assert(locker.slots())
              local shut = locker.info()
              assert(shut.slots == nil and shut.key == nil and shut.attached == nil)
              assert(need("denied", locker.newKey()):find("no password yet"))
              need("denied", locker.unload(1, "bottom"))
              need("denied", locker.survey())
              need("denied", locker.set({ password = "mine" }))
              assert(shut.password == false)
              local state = assert(relay.info())
              assert(state.key == nil and state.keySet == nil and state.port > 0)
              assert(need("denied", relay.newKey()):find("no password yet"))
              need("denied", backbone.terminals())
              need("denied", backbone.unpair())
              say("open")
              while true do
                local _, _, why = relay.newKey()
                if why and why:find("locked") then break end
                sleep(0.2)
              end
              -- A password which was not given: nothing either.
              assert(locker.info().slots == nil)
              local closed = relay.info()
              assert(closed.port == nil and closed.address == nil and closed.key == nil)
              need("denied", backbone.terminals())
              assert(locker.unlock("pw"))
              assert(relay.unlock("pw"))
              assert(backbone.unlock("pw"))
              local page = assert(locker.info())
              assert(page.attached and page.password and page.slots[1].code == "1357" and page.key == nil)
              local key = assert(locker.newKey())
              assert(locker.info().key == key)
              local made = assert(relay.newKey())
              assert(relay.info().key == made and relay.info().keySet)
              assert(assert(backbone.terminals()).total == 0)
              need("not_found", backbone.unpair())
              assert(locker.set({ password = "next" }))
              assert(locker.info().slots, "who set it stays unlocked")
              assert(locker.info().password)
              say("unlocked")
              while locker.info().slots do sleep(0.2) end
              assert(need("denied", locker.slots()):find("attached control"))
              say("off")
            end)
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void theOwnersPageIsForThePasswordOnly(GameTestHelper helper) {
        var owner = join(helper, "prog-rights");
        var relay = AT.north();
        var backbone = AT.south();
        var at = AT.west();
        // The computer in the middle touches all three.
        Devices.place(helper, at, ModContent.LOCKER, owner);
        Devices.place(helper, relay, ModContent.NETWORK_RELAY, owner);
        Devices.place(helper, backbone, ModContent.BACKBONE_TERMINAL, owner);
        var locker = locker(helper, at);
        locker.setCode(0, "1357");
        owner(helper, owner, locker, new LockerAction.Attached(true), "");
        TestComputers.boot(helper, AT, "computer_advanced", RIGHTS);
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, AT, "open")))
                .thenExecute(() -> {
                    // The locker's as its owner sets it on the screen; the others by the network.
                    owner(helper, owner, locker, new LockerAction.SetPassword("pw"), "password_set");
                    password(helper, backbone, "pw");
                    password(helper, relay, "pw");
                })
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, AT, "unlocked")))
                .thenExecute(() -> {
                    // The computer changed the password, so the owner is shut out until it is typed again.
                    owner(helper, owner, locker, new LockerAction.Attached(false), "denied");
                    Unlocks.setBy(Network.service(helper), owner,
                            Network.pos(helper, at));
                    owner(helper, owner, locker, new LockerAction.Attached(false), "");
                })
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, AT, "off")))
                .thenExecute(() -> done(helper, owner, at, relay, backbone, AT));
    }

    private static final String MOVES = PRELUDE + """
            run(function()
              local locker = assert(peripheral.find("trunkline_locker"))
              assert(locker.unlock("pw"))
              need("invalid", locker.unload(1, "above"))
              need("not_found", locker.unload(1, "back"))
              -- The chest below has room for four more loaves.
              assert(locker.unload(1, "bottom") == 4)
              assert(locker.slots()[1].used)
              say("four")
              while locker.slots()[2].used == false do sleep(0.2) end
              need("busy", locker.unload(2, "bottom"))
              say("busy")
              while not locker.info().slots[1].used or locker.info().slots[2].busy do sleep(0.2) end
              sleep(1)
              assert(locker.unload(1, "bottom", 10) == 10)
              assert(locker.unload(1, "bottom") == 50)
              assert(not locker.slots()[1].used, "an emptied slot is free")
              assert(locker.unload(1, "bottom") == 0)
              say("done")
            end)
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void takingOutMovesWhatFitsAndNothingTwice(GameTestHelper helper) {
        var owner = join(helper, "prog-moves-a");
        var other = join(helper, "prog-moves-b");
        helper.setBlock(BELOW, Blocks.CHEST);
        Devices.place(helper, AT, ModContent.LOCKER, owner);
        var locker = locker(helper, AT);
        var chest = chest(helper, BELOW);
        for (int i = 0; i < chest.getContainerSize(); i++) chest.setItem(i, new ItemStack(Items.DIRT, 64));
        chest.setItem(0, new ItemStack(Items.BREAD, 60));
        locker.contents().rows.set(0, new ItemStack(Items.BREAD, 64));
        locker.setCode(0, "1111");
        locker.stored();
        owner(helper, owner, locker, new LockerAction.Attached(true), "");
        owner(helper, owner, locker, new LockerAction.SetPassword("pw"), "password_set");
        var computer = WEST;
        TestComputers.boot(helper, computer, "computer_advanced", MOVES);
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, computer, "four")))
                .thenExecute(() -> {
                    helper.assertTrue(locker.contents().count(0) == 60, "kept: " + locker.contents().count(0));
                    helper.assertTrue(count(chest, Items.BREAD) == 64, "chest: " + count(chest, Items.BREAD));
                    // Somebody has slot 2 open.
                    locker.contents().rows.set(LockerContents.ROW, new ItemStack(Items.STICK, 2));
                    locker.setCode(1, "2222");
                    locker.stored();
                    var answer = LockerScreens.perform(other, locker, new LockerAction.Code("2222"));
                    helper.assertTrue(answer == null, "not opened: " + answer);
                })
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, computer, "busy")))
                .thenExecute(() -> {
                    other.closeContainer();
                    // A locker and a chest saved and read again, as over an unload, hold the same.
                    var registries = helper.getLevel().registryAccess();
                    locker.loadWithComponents(locker.saveWithoutMetadata(registries), registries);
                    chest.loadWithComponents(chest.saveWithoutMetadata(registries), registries);
                    helper.assertTrue(locker.contents().count(0) == 60 && count(chest, Items.BREAD) == 64,
                            "changed by loading");
                    chest.clearContent();
                })
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, computer, "done")))
                .thenExecute(() -> {
                    helper.assertTrue(locker.contents().count(0) == 0, "left: " + locker.contents().count(0));
                    helper.assertTrue(count(chest, Items.BREAD) == 60, "bread: " + count(chest, Items.BREAD));
                    other.leave();
                    done(helper, owner, AT, BELOW, computer);
                });
    }

    private static final String RACE = PRELUDE + """
            run(function()
              local locker = assert(peripheral.find("trunkline_locker"))
              assert(locker.unlock("pw"))
              say("ready")
              os.pullEvent("redstone")
              local mine = 0
              while true do
                local moved, code = locker.unload(1, "bottom", 1)
                if moved == 0 then break end
                if moved then mine = mine + moved else assert(code == "rate_limited", code) sleep(0.1) end
              end
              say("took " .. mine)
            end)
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void twoComputersAtOnceMoveEachThingOnce(GameTestHelper helper) {
        var owner = join(helper, "prog-race");
        helper.setBlock(BELOW, Blocks.CHEST);
        Devices.place(helper, AT, ModContent.LOCKER, owner);
        var locker = locker(helper, AT);
        locker.contents().rows.set(0, new ItemStack(Items.BREAD, 64));
        locker.setCode(0, "1111");
        locker.stored();
        owner(helper, owner, locker, new LockerAction.Attached(true), "");
        owner(helper, owner, locker, new LockerAction.SetPassword("pw"), "password_set");
        for (var computer : List.of(WEST, EAST)) TestComputers.boot(helper, computer, "computer_advanced", RACE);
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    says(helper, WEST, "ready");
                    says(helper, EAST, "ready");
                }))
                .thenExecute(() -> {
                    helper.setBlock(WEST.west(), Blocks.REDSTONE_BLOCK);
                    helper.setBlock(EAST.east(), Blocks.REDSTONE_BLOCK);
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    int sum = 0;
                    for (var computer : List.of(WEST, EAST)) {
                        var label = TestComputers.label(helper, computer);
                        helper.assertTrue(label.startsWith("took "), label);
                        sum += Integer.parseInt(label.substring(5));
                    }
                    helper.assertTrue(sum == 64, "the computers moved " + sum);
                }))
                .thenExecute(() -> {
                    helper.assertTrue(count(chest(helper, BELOW), Items.BREAD) == 64, "in the chest");
                    helper.assertTrue(locker.contents().count(0) == 0, "in the locker");
                    done(helper, owner, AT, BELOW, WEST, EAST, WEST.west(), EAST.east());
                });
    }

    private static final String PAIRING = PRELUDE + """
            run(function()
              local terminal = assert(peripheral.find("trunkline_backbone"))
              assert(terminal.unlock("pw"))
              local list = assert(terminal.terminals())
              assert(list.total == 1 and list.pages == 1 and not list.terminals[1].hasPassword)
              local far = list.terminals[1].position
              assert(need("denied", terminal.pair(far, "pw")):find("only a player"))
              say("open")
              while not assert(terminal.terminals()).terminals[1].hasPassword do sleep(0.2) end
              assert(need("denied", terminal.pair(far, "guess")):find("wrong password"))
              need("invalid", terminal.pair("nowhere", "pw"))
              assert(terminal.pair(far, "far"))
              assert(terminal.info().partner == far and terminal.info().present)
              assert(terminal.unpair())
              assert(not terminal.info().paired)
              say("done")
            end)
            """;

    /** A batch of its own: the server's rule for links is changed while it runs. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS, batch = "program_pairing")
    public void aProgramPairsOnlyWithThePasswordOfBothEnds(GameTestHelper helper) {
        var owner = join(helper, "prog-pair");
        var far = AT.east().east();
        Devices.place(helper, AT, ModContent.BACKBONE_TERMINAL, owner);
        Devices.place(helper, far, ModContent.BACKBONE_TERMINAL, owner);
        password(helper, AT, "pw");
        var budget = Network.engine(helper).backboneBudget();
        var before = budget.mode();
        budget.mode(BackboneBudget.Mode.UNLIMITED);
        TestComputers.boot(helper, WEST, "computer_advanced", PAIRING);
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, WEST, "open")))
                .thenExecute(() -> password(helper, far, "far"))
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, WEST, "done")))
                .thenExecute(() -> {
                    budget.mode(before);
                    done(helper, owner, AT, far, WEST);
                });
    }

    private static final String PHONE_AND_REGISTRY = PRELUDE + """
            run(function()
              local phone = assert(peripheral.find("trunkline_phone"))
              local registry = assert(peripheral.find("trunkline_registry"))
              local function refused(word)
                for _, call in ipairs({
                  function() return phone.signUp("10.0.0.9") end,
                  function() return phone.recents() end,
                  function() return phone.deleteRecent(1) end,
                  function() return phone.clearRecents() end,
                  function() return registry.names() end,
                }) do
                  local why = need("denied", call())
                  assert(why:find(word), why)
                end
              end
              refused("no password yet")
              -- Without a password what the screens show to everybody is open.
              assert(phone.info().speaker ~= nil)
              assert(registry.info().endings)
              assert(registry.providers())
              say("open")
              while not select(3, phone.recents()):find("locked") do sleep(0.2) end
              refused("locked")
              assert(phone.info().speaker == nil and phone.info().registration == nil)
              assert(registry.info().endings == nil)
              need("denied", registry.providers())
              need("denied", phone.unlock("guess"))
              need("denied", registry.unlock("guess"))
              refused("locked")
              assert(phone.unlock("pw"))
              assert(registry.unlock("pw"))
              assert(phone.info().speaker ~= nil)
              assert(phone.recents())
              assert(phone.clearRecents())
              need("not_found", phone.deleteRecent(1))
              need("invalid", phone.signUp(""))
              assert(registry.names().total == 0)
              say("done")
            end)
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void thePhoneAndTheRegistryRefuseWithoutThePassword(GameTestHelper helper) {
        var owner = join(helper, "prog-refuse-a");
        Devices.place(helper, WEST, ModContent.PHONE, owner);
        Devices.place(helper, EAST, ModContent.REGISTRY_NODE, owner);
        TestComputers.boot(helper, AT, "computer_advanced", PHONE_AND_REGISTRY);
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, AT, "open")))
                .thenExecute(() -> {
                    password(helper, WEST, "pw");
                    password(helper, EAST, "pw");
                })
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, AT, "done")))
                .thenExecute(() -> done(helper, owner, WEST, EAST, AT));
    }

    private static final String FAX_REFUSALS = PRELUDE + """
            run(function()
              local fax = assert(peripheral.find("trunkline_fax"))
              local function admin(word)
                need("denied", fax.signUp("10.0.0.9"))
                need("denied", fax.blocked())
                assert(assert(fax.access()).computers == nil, "who holds rights")
                local why = need("denied", fax.removeAccess(1))
                assert(why:find(word), why)
              end
              admin("no password yet")
              need("denied", fax.sendDocument("100"))
              say("none")
              while not fax.info().grants.send do sleep(0.2) end
              -- A right to send is no right to run the machine.
              admin("no password yet")
              need("not_found", fax.sendDocument("100"))
              say("send")
              while not select(3, fax.removeAccess(1)):find("locked") do sleep(0.2) end
              admin("locked")
              need("denied", fax.unlock("guess"))
              admin("locked")
              assert(fax.unlock("pw"))
              assert(fax.blocked())
              assert(#assert(fax.access().computers) == 1)
              need("not_found", fax.removeAccess(99999))
              need("invalid", fax.signUp(""))
              assert(fax.removeAccess(os.getComputerID()))
              need("denied", fax.sendDocument("100"))
              say("done")
            end)
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS)
    public void theFaxRefusesWithoutRightsOrPassword(GameTestHelper helper) {
        var owner = join(helper, "prog-refuse-b");
        Devices.place(helper, WEST, ModContent.FAX_MACHINE, owner);
        var fax = (FaxBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(WEST));
        var computer = TestComputers.boot(helper, AT, "computer_advanced", FAX_REFUSALS, new CompoundTag());
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, AT, "none")))
                .thenExecute(() -> fax.grants().set(computer, DeviceGrants.SEND))
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, AT, "send")))
                .thenExecute(() -> password(helper, WEST, "pw"))
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, AT, "done")))
                .thenExecute(() -> done(helper, owner, WEST, AT));
    }

    private static final String EXCHANGE = PRELUDE + """
            run(function()
              local address
              repeat
                local nic = trunkline.interfaces().eth0
                address = nic and nic.address
                sleep(0.2)
              until address
              -- The exchange is a package (examples/exchange), not part of the jar.
              if not fs.exists('/pkg/exchange') then fs.copy('/rom/trunkline-test/exchange', '/pkg/exchange') end
              shell.setAlias('pbxd', '/pkg/exchange/pbxd.lua')
              assert(shell.run('pbxd', 'init', '--signup', 'on'))
              say(address)
              shell.run('pbxd')
              error('the exchange stopped')
            end)
            """;

    private static final String CUSTOMER = PRELUDE + """
            run(function()
              local phone = assert(peripheral.find("trunkline_phone"))
              local faxes = { peripheral.find("trunkline_fax") }
              assert(#faxes == 2, "two fax machines")
              assert(phone.unlock("pw"))
              local function number(what, ask, read)
                assert(ask())
                for _ = 1, 300 do
                  local now = assert(read())
                  if now.number and now.registered then return now.number end
                  assert(now.signup == nil or now.signup == "pending", now.signup)
                  sleep(0.2)
                end
                error(what .. " got no number")
              end
              number("the phone", function() return phone.signUp("%s") end, phone.info)
              local numbers = {}
              for i, fax in ipairs(faxes) do
                numbers[i] = number("a fax", function() return fax.signUp("%s") end, fax.info)
              end
              say("registered")
              while not faxes[1].info().document do sleep(0.2) end
              local id = assert(faxes[1].sendDocument(numbers[2]))
              for _ = 1, 300 do
                local state = assert(faxes[1].sendStatus(id)).state
                if state == "delivered" or state == "receipt" then break end
                assert(state == "sending", state)
                sleep(0.2)
              end
              assert(#assert(faxes[2].inbox()) == 1, "nothing arrived")
              say("sent")
            end)
            """;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 4 * LuaPacing.TIMEOUT_TICKS, batch = "program_exchange")
    public void aProgramGetsNumbersAndSendsAFax(GameTestHelper helper) {
        var owner = join(helper, "prog-exchange");
        var router = new BlockPos(1, 2, 1);
        var nic = new BlockPos(7, 2, 1);
        var server = new BlockPos(7, 2, 0);
        var computer = new BlockPos(4, 2, 3);
        var phone = computer.south();
        var first = computer.west();
        var second = computer.east();
        var cables = List.of(new BlockPos(2, 2, 1), new BlockPos(3, 2, 1), new BlockPos(4, 2, 1),
                new BlockPos(5, 2, 1), new BlockPos(6, 2, 1), new BlockPos(3, 2, 2), new BlockPos(5, 2, 2),
                new BlockPos(2, 2, 2), new BlockPos(2, 2, 3), new BlockPos(2, 2, 4), new BlockPos(3, 2, 4));
        Devices.place(helper, router, ModContent.ROUTER, owner);
        for (var cable : cables) helper.setBlock(cable, ModContent.COPPER_CABLE);
        helper.setBlock(nic, ModContent.NETWORK_INTERFACE);
        Devices.place(helper, phone, ModContent.PHONE, owner);
        Devices.place(helper, first, ModContent.FAX_MACHINE, owner);
        Devices.place(helper, second, ModContent.FAX_MACHINE, owner);
        password(helper, phone, "pw");
        TestComputers.boot(helper, server, "computer_advanced", EXCHANGE);
        var machine = (FaxBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(first));
        var other = (FaxBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(second));
        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, server);
                    helper.assertTrue(label.matches("[0-9.]+"), "exchange: " + label);
                }))
                .thenIdle(100)
                .thenExecute(() -> {
                    var address = TestComputers.label(helper, server);
                    var id = TestComputers.boot(helper, computer, "computer_advanced",
                            CUSTOMER.formatted(address, address), new CompoundTag());
                    for (var each : List.of(machine, other)) {
                        each.grants().set(id, DeviceGrants.SEND | DeviceGrants.RECEIVE | DeviceGrants.ADMIN);
                    }
                })
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, computer, "registered")))
                .thenExecute(() -> {
                    var book = new ItemStack(Items.WRITTEN_BOOK);
                    book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(
                            Filterable.passThrough("Letter"), "prog", 0,
                            List.of(Filterable.passThrough((Component) Component.literal("Dear Bob"))), true));
                    machine.setItem(FaxBlockEntity.DOCUMENT, book);
                })
                .thenWaitUntil(LuaPacing.paced(() -> says(helper, computer, "sent")))
                .thenExecute(() -> {
                    machine.clearContent();
                    other.clearContent();
                    var blocks = new java.util.ArrayList<>(cables);
                    blocks.addAll(List.of(router, nic, server, computer, phone, first, second));
                    done(helper, owner, blocks.toArray(BlockPos[]::new));
                });
    }

    /**
     * The chest beside the locker lies in a chunk which is not loaded: as for a locker reached over a wired modem
     * while only its own chunk is kept. A computer beside such a locker would not run, so the test calls the
     * method itself, on the server thread as CC does.
     */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = LuaPacing.TIMEOUT_TICKS, batch = "program_unloaded")
    public void unloadingIntoAnUnloadedChunkIsRefused(GameTestHelper helper) {
        var owner = join(helper, "prog-unloaded");
        var level = helper.getLevel();
        // Far from every test, the locker on the last column of its chunk and the chest across the border.
        var at = new BlockPos(16 * 4000 + 15, helper.absolutePos(AT).getY(), 16 * 4000 + 8);
        var beside = at.east();
        var home = new ChunkPos(at);
        // A ticket which loads this chunk and no neighbour.
        level.getChunkSource().addRegionTicket(TicketType.FORCED, home, 0, home);
        level.setBlockAndUpdate(beside, Blocks.CHEST.defaultBlockState());
        ((ChestBlockEntity) level.getBlockEntity(beside)).setItem(0, new ItemStack(Items.DIRT, 5));
        level.setBlockAndUpdate(at, ModContent.LOCKER.defaultBlockState());
        var locker = (LockerBlockEntity) level.getBlockEntity(at);
        locker.setOwner(owner.getUUID());
        Network.service(helper).blockPlaced(level, at, (NetworkBlock) ModContent.LOCKER, owner.getUUID());
        locker.contents().rows.set(0, new ItemStack(Items.BREAD, 7));
        locker.setCode(0, "1111");
        locker.stored();
        locker.entry();
        Unlocks.setBy(Network.service(helper), owner, Positions.node(level, at));
        owner(helper, owner, locker, new LockerAction.SetPassword("pw"), "password_set");
        Unlocks.setBy(Network.service(helper), owner, Positions.node(level, at));
        var front = locker.getBlockState().getValue(LockerBlock.FACING);
        var side = front == Direction.EAST ? "front" : front.getOpposite() == Direction.EAST ? "back"
                : front.getCounterClockWise() == Direction.EAST ? "left" : "right";
        var computer = (IComputerAccess) Proxy.newProxyInstance(IComputerAccess.class.getClassLoader(),
                new Class<?>[] { IComputerAccess.class }, (proxy, method, args) -> switch (method.getName()) {
                    case "getID" -> 7421;
                    case "hashCode" -> 7421;
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
        var peripheral = (LockerPeripheral) locker.peripheral();
        owner(helper, owner, locker, new LockerAction.Attached(true), "");
        Network.engine(helper).keepUnlocked(7421, Positions.node(level, at));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(!level.isLoaded(beside), "the chest is still loaded"))
                .thenExecute(() -> {
                    var refused = unload(peripheral, computer, side);
                    helper.assertTrue(refused.length == 3 && "not_found".equals(refused[1])
                            && String.valueOf(refused[2]).contains("not loaded"), Arrays.toString(refused));
                    helper.assertTrue(!level.isLoaded(beside), "asking loaded the chunk");
                    helper.assertTrue(locker.contents().count(0) == 7, "kept: " + locker.contents().count(0));
                    var chest = (ChestBlockEntity) level.getBlockEntity(beside);
                    helper.assertTrue(chest.countItem(Items.BREAD) == 0 && chest.countItem(Items.DIRT) == 5,
                            "the chest changed");
                    var moved = unload(peripheral, computer, side);
                    helper.assertTrue(Integer.valueOf(7).equals(moved[0]), Arrays.toString(moved));
                    helper.assertTrue(locker.contents().count(0) == 0 && chest.countItem(Items.BREAD) == 7,
                            "once loaded");
                    chest.clearContent();
                    level.setBlockAndUpdate(beside, Blocks.AIR.defaultBlockState());
                    level.setBlockAndUpdate(at, Blocks.AIR.defaultBlockState());
                    level.getChunkSource().removeRegionTicket(TicketType.FORCED, home, 0, home);
                    owner.leave();
                    helper.succeed();
                });
    }

    private static Object[] unload(LockerPeripheral locker, IComputerAccess computer, String side) {
        try {
            return locker.unload(computer, new ObjectArguments(1.0, side));
        } catch (LuaException e) {
            throw new IllegalStateException(e);
        }
    }
}
