package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.CellListener;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.CellState;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.cell.PhoneData;
import dev.trunkline.mod.cell.PhoneDirectory;
import dev.trunkline.mod.net.TreeNbt;
import dev.trunkline.mod.persist.WorldStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;

/** Cellphones carried by players, on real access points, a phone block and a computer running webd. */
public final class CellGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 2);
    private static final BlockPos AP = new BlockPos(2, 2, 2);
    private static final BlockPos PHONE_CABLE = new BlockPos(3, 2, 1);
    private static final BlockPos PHONE = new BlockPos(3, 2, 0);
    private static final BlockPos CABLE = new BlockPos(4, 2, 2);
    private static final BlockPos NIC = new BlockPos(5, 2, 2);
    private static final BlockPos COMPUTER = new BlockPos(6, 2, 2);
    private static final int FAR_Z = 34;
    private static final BlockPos FAR_AP = new BlockPos(3, 2, FAR_Z);
    private static final BlockPos HERE = new BlockPos(1, 2, 4);
    private static final BlockPos THERE = new BlockPos(3, 2, FAR_Z + 2);
    private static final BlockPos NOWHERE = new BlockPos(3, 2, 300);
    private static final String SSID = "cell-gt";
    private static final String KEY = "sesame-street";

    /**
     * webd with its sample site, and beside it a small exchange which follows the protocol of ui.md section 4:
     * it hands out numbers, takes registrations and passes messages on.
     */
    private static final String SERVER = """
            local ok, problem = pcall(function()
              local net = require('trunkline.net')
              local json = require('trunkline.json')
              local address
              repeat
                sleep(0.5)
                local eth = trunkline.interfaces().eth0
                address = eth and eth.address
              until address
              shell.run('webd', 'init')
              local socket = assert(net.udp(5060))
              local numbers, places, waiting, nextNumber = {}, {}, {}, 410
              local function send(to, port, message) socket:send(to, port, json.encode(message)) end
              local function exchange()
                while true do
                  local from, port, data = socket:receive(5)
                  local m = from and json.decode(data, 8192)
                  if m and m.m == 'SIGNUP' then
                    local key = tostring(m.verifier)
                    if not numbers[key] then
                      numbers[key] = tostring(nextNumber)
                      nextNumber = nextNumber + 1
                    end
                    send(from, port, { v = 1, m = 'OK', re = 'SIGNUP', call = m.call, seq = m.seq,
                      number = numbers[key], account = numbers[key], domain = '' })
                  elseif m and m.m == 'REGISTER' then
                    places[m.from] = { from, port }
                    send(from, port, { v = 1, m = 'OK', re = 'REGISTER', call = m.call, seq = m.seq, expires = 120 })
                  elseif m and m.m == 'MESSAGE' then
                    local target = places[m.to]
                    if target then
                      waiting[m.id] = { from, port, m.call, m.seq }
                      send(target[1], target[2], { v = 1, m = 'MESSAGE', call = m.id, seq = 1, id = m.id,
                        from = m.from, to = m.to, text = m.text, sentAt = m.sentAt })
                    else
                      send(from, port, { v = 1, m = 'ERROR', re = 'MESSAGE', call = m.call, seq = m.seq,
                        id = m.id, code = 'not_found' })
                    end
                  elseif m and m.m == 'OK' and waiting[m.id] then
                    local back = waiting[m.id]
                    send(back[1], back[2], { v = 1, m = 'OK', re = 'MESSAGE', call = back[3], seq = back[4],
                      id = m.id, state = 'delivered' })
                  end
                end
              end
              os.setComputerLabel('ready ' .. address)
              parallel.waitForAny(exchange, function() shell.run('webd') end)
              error('stopped')
            end)
            if not ok then os.setComputerLabel('E ' .. tostring(problem)) end
            """;

    private static CellService cells(GameTestHelper helper) {
        var service = CellService.current();
        helper.assertTrue(service != null, "no cellphone service");
        return service;
    }

    private static CellState state(GameTestHelper helper, ServerPlayer player, UUID phone) {
        try {
            return cells(helper).state(player, phone);
        } catch (NetException e) {
            helper.fail("state: " + e.code);
            return null;
        }
    }

    private static void refused(GameTestHelper helper, String code, Runnable action) {
        try {
            action.run();
        } catch (NetException e) {
            helper.assertTrue(e.code.equals(code), "refused with " + e.code + ", not " + code);
            return;
        }
        helper.fail("not refused: " + code);
    }

    private static String blockAddress(GameTestHelper helper) {
        var info = Network.engine(helper).builtinHost(Network.pos(helper, PHONE)).interfaces().getFirst();
        helper.assertTrue(info.address() != null, "the phone block has no address");
        return info.address().address().toString();
    }

    private static int blockHost(GameTestHelper helper) {
        return Network.engine(helper).phones().hostId(Network.pos(helper, PHONE));
    }

    private static String text(CellService.Web web) {
        var out = new StringBuilder();
        if (web.page() != null) {
            for (var block : web.page().blocks()) block.spans().forEach(s -> out.append(s.text()).append(' '));
        }
        return out.toString();
    }

    private static void loaded(GameTestHelper helper, ServerPlayer player, UUID phone, String expected) {
        var web = cells(helper).web(player, phone);
        helper.assertTrue(!web.loading() && text(web).contains(expected), "page: loading=" + web.loading() + " "
                + (web.page() == null ? "none" : web.page().error() + " " + text(web)));
    }

    /** What the screen engineer's listener would be told. */
    private static final class Heard implements CellListener {
        final List<String> events = new ArrayList<>();

        @Override
        public void open(ServerPlayer player, UUID phone) {
            events.add("open " + phone);
        }

        @Override
        public void ringing(ServerPlayer player, UUID phone, String callId, String caller, boolean ringing) {
            events.add((ringing ? "ring " : "quiet ") + phone);
        }

        @Override
        public void message(ServerPlayer player, UUID phone, String from, String text) {
            events.add("message " + phone + " " + from + " " + text);
        }
    }

    private static PhoneDirectory storedOnDisk(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        server.overworld().getDataStorage().save();
        WorldStore.get(server).flush();
        var folder = server.getWorldPath(LevelResource.ROOT).resolve("data/trunkline/phones");
        try (var files = Files.list(folder)) {
            var phones = new ArrayList<Tree>();
            var all = new Tree();
            for (var file : files.filter(f -> f.toString().endsWith(".dat")).toList()) {
                var tree = TreeNbt.read(NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()).getCompound("data"));
                tree.asMap().forEach(all::put);
                phones.addAll(tree.getTrees("phones"));
            }
            // A world in which no phone was ever saved has no file.
            return phones.isEmpty() ? new PhoneDirectory() : PhoneDirectory.load(all.put("phones", phones));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 4 * LuaPacing.TIMEOUT_TICKS, batch = "cell")
    public void cellphonesSignUpCallTextBrowseRoamAndKeepTheirData(GameTestHelper helper) {
        var alice = Players.join(helper, "cell-alice", HERE);
        var bob = Players.join(helper, "cell-bob", HERE);
        var heard = new Heard();
        CellService.listen(heard);

        Devices.place(helper, ROUTER, ModContent.ROUTER, alice);
        // The second access point is on another side of the router, and so on another subnet.
        Devices.plainRouter(helper, ROUTER);
        Devices.place(helper, AP, ModContent.ACCESS_POINT, alice);
        helper.setBlock(PHONE_CABLE, ModContent.COPPER_CABLE);
        Devices.place(helper, PHONE, ModContent.PHONE, alice);
        helper.setBlock(CABLE, ModContent.COPPER_CABLE);
        helper.setBlock(NIC, ModContent.NETWORK_INTERFACE);
        var far = new ArrayList<BlockPos>();
        for (int z = ROUTER.getZ() + 1; z < FAR_Z; z++) far.add(new BlockPos(ROUTER.getX(), 2, z));
        far.forEach(pos -> helper.setBlock(pos, ModContent.COPPER_CABLE));
        Devices.place(helper, FAR_AP, ModContent.ACCESS_POINT, alice);
        var service = Network.service(helper);
        var settings = Map.of("ssid", SSID, "key", KEY, "range", "20");
        service.changeSettings(Network.pos(helper, AP), settings);
        service.changeSettings(Network.pos(helper, FAR_AP), settings);
        TestComputers.boot(helper, COMPUTER, "computer_advanced", SERVER);

        var mine = new ItemStack(ModContent.CELLPHONE);
        var theirs = new ItemStack(ModContent.CELLPHONE);
        alice.getInventory().setItem(0, mine);
        bob.getInventory().setItem(0, theirs);

        var a = new UUID[1];
        var b = new UUID[1];
        var server = new String[1];
        var number = new String[2];
        var firstAddress = new String[1];
        var sent = new int[1];

        helper.startSequence()
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var label = TestComputers.label(helper, COMPUTER);
                    helper.assertTrue(label.startsWith("ready "), "server: " + label);
                    server[0] = label.substring(6);
                    helper.assertTrue(CellphoneItem.id(mine) != null && CellphoneItem.id(theirs) != null, "no ids");
                }))
                .thenExecute(() -> {
                    a[0] = CellphoneItem.id(mine);
                    b[0] = CellphoneItem.id(theirs);
                    helper.assertTrue(!a[0].equals(b[0]), "two phones, one id");
                    service.changeSettings(Network.pos(helper, AP), Map.of("carrier", server[0]));
                    service.changeSettings(Network.pos(helper, FAR_AP), Map.of("carrier", server[0]));
                    refused(helper, "not_held", () -> cells(helper).state(bob, a[0]));
                    refused(helper, "not_held", () -> cells(helper).contacts(bob, a[0]));
                    refused(helper, "denied", () -> cells(helper).join(alice, a[0], SSID, "wrong"));
                    cells(helper).join(alice, a[0], SSID, KEY);
                    cells(helper).join(bob, b[0], SSID, KEY);
                    mine.use(helper.getLevel(), alice, net.minecraft.world.InteractionHand.MAIN_HAND);
                    cells(helper).open(alice, mine);
                    helper.assertTrue(heard.events.contains("open " + a[0]), "not opened: " + heard.events);
                })
                // Signal, network, carrier and an address of its own.
                .thenWaitUntil(LuaPacing.paced(() -> {
                    for (var each : List.of(state(helper, alice, a[0]), state(helper, bob, b[0]))) {
                        helper.assertTrue(each.online() && SSID.equals(each.network()) && each.signal() > 0
                                && server[0].equals(each.carrier()), "not on the network: " + each);
                    }
                    firstAddress[0] = state(helper, alice, a[0]).address();
                }))
                // Sign-up in one step with the carrier.
                .thenExecute(() -> {
                    cells(helper).signUp(alice, a[0], "", "Alice");
                    cells(helper).signUp(bob, b[0], null, "Bob");
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var one = state(helper, alice, a[0]);
                    var two = state(helper, bob, b[0]);
                    helper.assertTrue(one.number() != null && one.registered() && two.number() != null
                            && two.registered(), "sign-up: " + one + " / " + two);
                    number[0] = one.number();
                    number[1] = two.number();
                }))
                // Texting through the exchange, to a number.
                .thenExecute(() -> {
                    helper.assertTrue(!number[0].equals(number[1]), "one number for two phones");
                    refused(helper, "exists", () -> cells(helper).signUp(alice, a[0], "", "Alice"));
                    cells(helper).saveContact(bob, b[0], new PhoneData.Contact(0, "Alice", number[0], ""));
                    refused(helper, "invalid", () -> cells(helper).send(alice, a[0], number[1], "x".repeat(501)));
                    sent[0] = cells(helper).send(alice, a[0], number[1], "hello Bob \u00e9").key();
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var out = cells(helper).messages(alice, a[0]);
                    helper.assertTrue(out.size() == 1 && out.getFirst().state() == PhoneData.Delivery.DELIVERED,
                            "not delivered: " + out);
                    var in = cells(helper).conversation(bob, b[0], number[0]);
                    helper.assertTrue(in.size() == 1 && in.getFirst().text().equals("hello Bob \u00e9")
                            && in.getFirst().verified(), "not received: " + in);
                    helper.assertTrue(state(helper, bob, b[0]).unread() == 1, "no unread badge");
                    // No certificate at this exchange, so the message is not signed.
                    helper.assertTrue(!in.getFirst().signed()
                            && heard.events.contains("message " + b[0] + " Alice hello Bob \u00e9"),
                            "not told: " + heard.events);
                }))
                // And directly, phone to phone.
                .thenExecute(() -> {
                    cells(helper).markRead(bob, b[0], number[0]);
                    helper.assertTrue(state(helper, bob, b[0]).unread() == 0, "still unread");
                    cells(helper).send(bob, b[0], "ip:" + firstAddress[0], "direct");
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var out = cells(helper).messages(bob, b[0]);
                    helper.assertTrue(out.getLast().state() == PhoneData.Delivery.DELIVERED, "direct: " + out);
                    helper.assertTrue(cells(helper).messages(alice, a[0]).size() == 2, "not received");
                }))
                // A phone block calls the cellphone; its holder answers.
                .thenExecute(() -> Network.engine(helper).phones().dial(blockHost(helper), "ip:" + firstAddress[0],
                        true))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var call = state(helper, alice, a[0]).call();
                    helper.assertTrue(call != null && call.state().equals(PhoneState.RINGING_IN.code()), "call: " + call);
                    helper.assertTrue(heard.events.contains("ring " + a[0]), "no banner: " + heard.events);
                }))
                .thenExecute(() -> {
                    var call = state(helper, alice, a[0]).call();
                    refused(helper, "not_held", () -> cells(helper).answer(bob, a[0], call.callId()));
                    helper.assertTrue(!cells(helper).answer(alice, a[0], UUID.randomUUID().toString()),
                            "answered a call that was never shown");
                    helper.assertTrue(cells(helper).answer(alice, a[0], call.callId()), "answer");
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var call = state(helper, alice, a[0]).call();
                    helper.assertTrue(call != null && call.state().equals(PhoneState.ACTIVE.code()) && call.consented(),
                            "call: " + call);
                    helper.assertTrue(heard.events.contains("quiet " + a[0]), "banner left up");
                    var block = Network.engine(helper).phones().status(blockHost(helper));
                    helper.assertTrue(block.state() == PhoneState.ACTIVE, "block: " + block);
                    helper.assertTrue(alice.getUUID().equals(service.phones()
                            .playerOf(cells(helper).hostId(a[0]))), "whose microphone");
                }))
                .thenExecute(() -> {
                    cells(helper).mute(alice, a[0], true);
                    helper.assertTrue(state(helper, alice, a[0]).call().muted(), "not muted");
                    cells(helper).hangup(alice, a[0]);
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var recents = cells(helper).recents(alice, a[0]);
                    helper.assertTrue(recents.size() == 1 && recents.getFirst().answered()
                            && !recents.getFirst().outgoing(), "recents: " + recents);
                    var block = Network.engine(helper).phones().status(blockHost(helper));
                    helper.assertTrue(block.state() != PhoneState.ACTIVE, "block: " + block);
                }))
                // The cellphone calls the block, which answers, and then the phone changes hands.
                .thenIdle(40)
                .thenExecute(() -> cells(helper).dial(alice, a[0], "ip:" + blockAddress(helper)))
                .thenWaitUntil(LuaPacing.paced(() -> helper.assertTrue(
                        Network.engine(helper).phones().status(blockHost(helper)).state() == PhoneState.RINGING_IN,
                        "block: " + Network.engine(helper).phones().status(blockHost(helper)))))
                .thenExecute(() -> {
                    var phones = Network.engine(helper).phones();
                    phones.answer(blockHost(helper), phones.status(blockHost(helper)).callId());
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var call = state(helper, alice, a[0]).call();
                    helper.assertTrue(call != null && call.state().equals(PhoneState.ACTIVE.code()) && call.consented(),
                            "call: " + call);
                }))
                .thenExecute(() -> {
                    alice.getInventory().setItem(0, ItemStack.EMPTY);
                    bob.getInventory().setItem(1, mine);
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var call = state(helper, bob, a[0]).call();
                    helper.assertTrue(call != null && !call.consented(), "the microphone stayed open: " + call);
                }))
                .thenExecute(() -> {
                    refused(helper, "not_held", () -> cells(helper).state(alice, a[0]));
                    refused(helper, "not_held", () -> cells(helper).hangup(alice, a[0]));
                    helper.assertTrue(state(helper, bob, a[0]).number().equals(number[0]), "number lost");
                    // Dropped: nobody carries it, so it is off and the call is over.
                    bob.getInventory().setItem(1, ItemStack.EMPTY);
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    refused(helper, "not_held", () -> cells(helper).state(bob, a[0]));
                    var block = Network.engine(helper).phones().status(blockHost(helper));
                    helper.assertTrue(block.state() != PhoneState.ACTIVE, "block still in the call: " + block);
                }))
                .thenExecute(() -> alice.getInventory().setItem(0, mine))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var back = state(helper, alice, a[0]);
                    helper.assertTrue(back.online() && back.registered() && number[0].equals(back.number()),
                            "after picking it up: " + back);
                }))
                // A copied item is a second phone with nothing on it.
                .thenExecute(() -> alice.getInventory().setItem(1, mine.copy()))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var copy = CellphoneItem.id(alice.getInventory().getItem(1));
                    helper.assertTrue(!a[0].equals(copy), "the copy kept the id");
                    helper.assertTrue(state(helper, alice, copy).number() == null, "the copy has the number");
                    helper.assertTrue(cells(helper).messages(alice, copy).isEmpty(), "the copy has the messages");
                    helper.assertTrue(a[0].equals(CellphoneItem.id(mine))
                            && number[0].equals(state(helper, alice, a[0]).number()), "the original changed");
                }))
                // The web, from the phone's own address: a page, a link and a form.
                .thenExecute(() -> {
                    alice.getInventory().setItem(1, ItemStack.EMPTY);
                    cells(helper).navigate(alice, a[0], server[0]);
                })
                .thenWaitUntil(LuaPacing.paced(() -> loaded(helper, alice, a[0], "It works")))
                .thenExecute(() -> {
                    var link = cells(helper).web(alice, a[0]).page().blocks().stream()
                            .flatMap(block -> block.spans().stream()).filter(s -> s.link() != null).findFirst();
                    helper.assertTrue(link.isPresent(), "no link");
                    cells(helper).navigate(alice, a[0], link.get().link());
                })
                .thenWaitUntil(LuaPacing.paced(() -> loaded(helper, alice, a[0], "Hello stranger")))
                .thenExecute(() -> {
                    var fields = cells(helper).web(alice, a[0]).page().forms().getFirst().fields();
                    int name = 0;
                    while (!fields.get(name).name().equals("name")) name++;
                    helper.assertTrue(cells(helper).submit(alice, a[0], 0, Map.of(name, "Cell Phone"), -1), "submit");
                })
                .thenWaitUntil(LuaPacing.paced(() -> loaded(helper, alice, a[0], "Hello Cell Phone")))
                // Walking over to the second access point, which has the same name.
                .thenExecute(() -> alice.standAt(helper, THERE))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var roamed = state(helper, alice, a[0]);
                    helper.assertTrue(roamed.online() && roamed.signal() == 4 && !roamed.address()
                            .equals(firstAddress[0]) && roamed.registered(), "roaming: " + roamed);
                }))
                .thenExecute(() -> alice.standAt(helper, NOWHERE))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var lost = state(helper, alice, a[0]);
                    helper.assertTrue(lost.signal() == 0 && lost.network() == null && !lost.online(), "lost: " + lost);
                }))
                .thenExecute(() -> cells(helper).send(alice, a[0], number[1], "from nowhere"))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var last = cells(helper).messages(alice, a[0]).getLast();
                    helper.assertTrue(last.state() == PhoneData.Delivery.FAILED, "sent without a network: " + last);
                }))
                .thenExecute(() -> alice.standAt(helper, HERE))
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var back = state(helper, alice, a[0]);
                    helper.assertTrue(back.online() && back.registered(), "back: " + back);
                }))
                .thenExecute(() -> {
                    var failed = cells(helper).messages(alice, a[0]).getLast();
                    // Sent again, as from the list of texts: the one which did not go out is deleted.
                    cells(helper).deleteMessage(alice, a[0], failed.key());
                    cells(helper).send(alice, a[0], number[1], failed.text());
                })
                .thenWaitUntil(LuaPacing.paced(() -> {
                    var last = cells(helper).messages(alice, a[0]).getLast();
                    helper.assertTrue(last.state() == PhoneData.Delivery.DELIVERED, "retry: " + last);
                }))
                .thenExecute(() -> {
                    cells(helper).saveBookmark(alice, a[0], new PhoneData.Bookmark(0, "Home", server[0]));
                    cells(helper).settings(alice, a[0], new PhoneData.Settings(2, true, 3));
                    var stored = storedOnDisk(helper).get(a[0]);
                    helper.assertTrue(stored != null, "not saved");
                    helper.assertTrue(number[0].equals(stored.config().number()), "number not saved");
                    helper.assertTrue(stored.bookmarks().size() == 1 && stored.recents().size() == 2
                            && stored.messages().size() == 3 && stored.settings().silent(), "saved: "
                            + stored.bookmarks() + stored.recents() + stored.messages());
                    helper.assertTrue(storedOnDisk(helper).get(b[0]).contacts().getFirst().name().equals("Alice"),
                            "contact not saved");
                    CellService.unlisten(heard);
                    alice.getInventory().clearContent();
                    bob.getInventory().clearContent();
                    alice.leave();
                    bob.leave();
                    Network.clear(helper, AP, FAR_AP, ROUTER, PHONE_CABLE, PHONE, CABLE, NIC, COMPUTER);
                    Network.clear(helper, far.toArray(BlockPos[]::new));
                })
                .thenSucceed();
    }

    /** Walking out of a Wi-Fi network and back, with a tower around: no typing after the first time. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 1200, batch = "known_networks")
    public void aPhoneRemembersItsNetworksAndPrefersWifi(GameTestHelper helper) {
        var ap = new BlockPos(2, 2, 2);
        var router = new BlockPos(3, 2, 2);
        var tower = new BlockPos(3, 2, 3);
        var near = new BlockPos(1, 2, 2);
        var away = new BlockPos(3, 2, 40);
        var alice = Players.join(helper, "cell-known", near);
        Devices.place(helper, router, ModContent.ROUTER, alice);
        Devices.place(helper, ap, ModContent.ACCESS_POINT, alice);
        Devices.place(helper, tower, ModContent.RADIO_TOWER, alice);
        var service = Network.service(helper);
        service.changeSettings(Network.pos(helper, ap), Map.of("ssid", "kn-home", "key", KEY, "range", "8"));
        service.changeSettings(Network.pos(helper, tower), Map.of("channel", "kn-tower", "key", "tower-key"));
        var item = new ItemStack(ModContent.CELLPHONE);
        alice.getInventory().setItem(0, item);
        var phone = new UUID[1];
        var told = new ArrayList<String>();
        var heard = new CellListener() {
            @Override
            public void passwordChanged(ServerPlayer player, UUID id, String ssid) {
                told.add(ssid);
            }
        };
        CellService.listen(heard);
        Runnable onWifi = () -> {
            var state = state(helper, alice, phone[0]);
            helper.assertTrue("kn-home".equals(state.network()) && "ap".equals(state.kind()) && state.online(),
                    "not on Wi-Fi: " + state.network() + " " + state.address());
        };
        Runnable onTower = () -> {
            var state = state(helper, alice, phone[0]);
            helper.assertTrue("kn-tower".equals(state.network()) && "tower".equals(state.kind()) && state.online(),
                    "not on the tower: " + state.network() + " " + state.address());
        };

        helper.startSequence()
                .thenExecuteAfter(5, () -> {
                    phone[0] = cells(helper).phonesOf(alice).getFirst();
                    refused(helper, "denied", () -> cells(helper).join(alice, phone[0], "kn-tower", "wrong"));
                    helper.assertTrue(cells(helper).knownNetworks(alice, phone[0]).isEmpty(), "a wrong key was saved");
                    cells(helper).join(alice, phone[0], "kn-tower", "tower-key");
                    cells(helper).join(alice, phone[0], "kn-home", KEY);
                    cells(helper).leave(alice, phone[0]);
                })
                .thenWaitUntil(onWifi)
                .thenExecute(() -> alice.standAt(helper, away))
                .thenWaitUntil(onTower)
                .thenExecute(() -> alice.standAt(helper, near))
                .thenExecuteAfter(40, onTower)
                .thenWaitUntil(onWifi)
                .thenExecute(() -> {
                    var known = cells(helper).knownNetworks(alice, phone[0]);
                    helper.assertTrue(known.size() == 2 && known.getFirst().ssid().equals("kn-home")
                            && known.getFirst().connected() && known.getFirst().password(), "known: " + known);
                    service.changeSettings(Network.pos(helper, ap), Map.of("key", "another-key"));
                })
                .thenWaitUntil(onTower)
                .thenExecuteAfter(60, () -> {
                    helper.assertTrue(told.equals(List.of("kn-home")), "told " + told);
                    helper.assertTrue(cells(helper).knownNetworks(alice, phone[0]).stream()
                            .anyMatch(k -> k.ssid().equals("kn-home") && k.changed()), "not marked");
                    var home = cells(helper).knownNetworks(alice, phone[0]).stream()
                            .filter(k -> k.ssid().equals("kn-tower")).findFirst().orElseThrow();
                    cells(helper).forgetNetwork(alice, phone[0], home.id());
                })
                .thenExecuteAfter(20, () -> {
                    helper.assertTrue(state(helper, alice, phone[0]).network() == null, "still on a forgotten one");
                    cells(helper).restoreNetwork(alice, phone[0]);
                })
                .thenWaitUntil(onTower)
                .thenExecute(() -> {
                    CellService.unlisten(heard);
                    Network.clear(helper, ap, router, tower);
                    alice.leave();
                })
                .thenSucceed();
    }

}
