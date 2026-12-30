package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.phone.CallInfo;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.gui.phone.PhoneAction;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/** Hold, swap, conference, transfer, block and do not disturb between three carried cellphones. */
public final class CallFeatureGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 2);
    private static final BlockPos AP = new BlockPos(2, 2, 2);

    private static final class Phone {
        final GameTestHelper helper;
        final ServerPlayer player;
        final ItemStack stack = new ItemStack(ModContent.CELLPHONE);
        UUID id;
        String address;

        Phone(GameTestHelper helper, String name, BlockPos at) {
            this.helper = helper;
            player = Players.join(helper, name, at);
            player.getInventory().setItem(0, stack);
        }

        CellService cells() {
            return CellService.current();
        }

        List<CallInfo> calls() {
            return cells().calls(player, id);
        }

        boolean act(PhoneAction action) {
            return cells().control(player, id, action);
        }

        CallInfo with(Phone other) {
            return calls().stream().filter(c -> c.peer().contains(other.address)).findFirst().orElse(null);
        }

        String ip() {
            return "ip:" + address;
        }

        void online() {
            id = CellphoneItem.id(stack);
            helper.assertTrue(id != null, "no id");
            var state = cells().state(player, id);
            helper.assertTrue(state.online(), "not on the network: " + state);
            address = state.address();
        }

        void is(Phone other, PhoneState state) {
            var call = with(other);
            helper.assertTrue(call != null && call.state() == state,
                    player.getScoreboardName() + " should be " + state + ": " + calls());
        }

        void idle() {
            helper.assertTrue(calls().isEmpty(), player.getScoreboardName() + " still has " + calls());
        }
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 1200, batch = "calls")
    public void threePhonesHoldSwapConferTransferAndTurnCallsAway(GameTestHelper helper) {
        var owner = Players.join(helper, "calls-owner", new BlockPos(1, 2, 3));
        Devices.place(helper, ROUTER, ModContent.ROUTER, owner);
        Devices.place(helper, AP, ModContent.ACCESS_POINT, owner);
        Network.service(helper).changeSettings(Network.pos(helper, AP), Map.of("ssid", "calls-gt", "range", "20"));
        var a = new Phone(helper, "calls-alice", new BlockPos(1, 2, 4));
        var b = new Phone(helper, "calls-bob", new BlockPos(2, 2, 4));
        var c = new Phone(helper, "calls-carol", new BlockPos(3, 2, 4));
        var offer = new String[1];

        helper.startSequence()
                .thenWaitUntil(() -> {
                    a.online();
                    b.online();
                    c.online();
                })
                // A call, and a second one which puts the first on hold.
                .thenExecute(() -> a.act(new PhoneAction.Dial(b.ip())))
                .thenWaitUntil(() -> b.is(a, PhoneState.RINGING_IN))
                .thenExecute(() -> helper.assertTrue(b.act(new PhoneAction.Answer(b.with(a).callId())), "answer"))
                .thenWaitUntil(() -> a.is(b, PhoneState.ACTIVE))
                .thenExecute(() -> a.act(new PhoneAction.Dial(c.ip())))
                .thenWaitUntil(() -> c.is(a, PhoneState.RINGING_IN))
                .thenExecute(() -> c.act(new PhoneAction.Answer(c.with(a).callId())))
                .thenWaitUntil(() -> {
                    a.is(c, PhoneState.ACTIVE);
                    helper.assertTrue(a.with(b).held(), "the first call is not held: " + a.calls());
                    helper.assertTrue(b.with(a).heldByPeer(), "Bob does not know: " + b.calls());
                })
                // Swap, then a conference. A click made before somebody joined is refused.
                .thenExecute(() -> helper.assertTrue(a.act(new PhoneAction.Unhold(a.with(b).callId())), "swap"))
                .thenWaitUntil(() -> helper.assertTrue(!a.with(b).held() && a.with(c).held(), "swap: " + a.calls()))
                .thenExecute(() -> {
                    helper.assertTrue(!a.act(new PhoneAction.Conference(List.of(a.with(b).callId()))),
                            "a stale conference click was taken");
                    helper.assertTrue(!a.act(new PhoneAction.Answer(a.with(b).callId())), "answered twice");
                    helper.assertTrue(a.act(new PhoneAction.Conference(
                            a.calls().stream().map(CallInfo::callId).toList())), "conference");
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(a.calls().size() == 2 && a.calls().stream().allMatch(x -> x.hosting()
                            && !x.held()), "host: " + a.calls());
                    helper.assertTrue(b.with(a).members().size() == 1, "Bob sees nobody: " + b.calls());
                    helper.assertTrue(!Network.engine(helper).phones().conferenceLinks().isEmpty(),
                            "the members cannot hear each other");
                })
                .thenExecute(() -> a.act(new PhoneAction.EndAll(a.calls().getFirst().callId())))
                .thenWaitUntil(() -> {
                    a.idle();
                    b.idle();
                    c.idle();
                })
                // Transfer now: Bob is asked, and nothing rings until he presses Connect.
                .thenExecute(() -> a.act(new PhoneAction.Dial(b.ip())))
                .thenWaitUntil(() -> b.is(a, PhoneState.RINGING_IN))
                .thenExecute(() -> b.act(new PhoneAction.Answer(b.with(a).callId())))
                .thenWaitUntil(() -> a.is(b, PhoneState.ACTIVE))
                .thenExecute(() -> helper.assertTrue(
                        a.act(new PhoneAction.Transfer(a.with(b).callId(), c.ip())), "transfer"))
                .thenWaitUntil(() -> {
                    var offers = b.cells().offers(b.player, b.id);
                    helper.assertTrue(offers.size() == 1, "no offer: " + offers);
                    offer[0] = offers.getFirst().offerId();
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    c.idle();
                    helper.assertTrue(b.act(new PhoneAction.Connect(offer[0])), "connect");
                })
                .thenWaitUntil(() -> c.is(b, PhoneState.RINGING_IN))
                .thenExecute(() -> c.act(new PhoneAction.Answer(c.with(b).callId())))
                .thenWaitUntil(() -> {
                    b.is(c, PhoneState.ACTIVE);
                    a.idle();
                })
                .thenExecute(() -> b.act(new PhoneAction.HangUp(b.with(c).callId())))
                .thenWaitUntil(() -> c.idle())
                // Blocked: the phone never rings and the caller is only told "unavailable".
                .thenExecute(() -> {
                    c.cells().block(c.player, c.id, a.ip(), true);
                    a.act(new PhoneAction.Dial(c.ip()));
                })
                .thenWaitUntil(() -> {
                    var call = a.cells().state(a.player, a.id).call();
                    helper.assertTrue(call != null && call.reason() != null && call.reason().equals("unavailable"),
                            "blocked: " + call);
                })
                .thenExecute(() -> {
                    c.idle();
                    helper.assertTrue(c.cells().data(c.player, c.id).missed() == 0, "a blocked call left a trace");
                    c.cells().block(c.player, c.id, a.ip(), false);
                    c.cells().doNotDisturb(c.player, c.id, true);
                    a.act(new PhoneAction.Dial(c.ip()));
                })
                // Do not disturb: no ring, but it shows as missed.
                .thenWaitUntil(() -> helper.assertTrue(c.cells().data(c.player, c.id).missed() == 1, "not missed"))
                .thenWaitUntil(() -> a.idle())
                .thenExecute(() -> {
                    c.idle();
                    owner.leave();
                    ((Players.Recorder) a.player).leave();
                    ((Players.Recorder) b.player).leave();
                    ((Players.Recorder) c.player).leave();
                    Network.clear(helper, ROUTER, AP);
                })
                .thenSucceed();
    }
}
