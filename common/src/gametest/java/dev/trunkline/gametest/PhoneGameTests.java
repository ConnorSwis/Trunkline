package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.phone.ActiveCall;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.core.phone.PhoneStatus;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.gui.phone.PhoneAction;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/** Two telephones on two subnets of a router, used by two players. */
public final class PhoneGameTests {
    private static final BlockPos ROUTER = new BlockPos(3, 2, 2);
    private static final BlockPos LEFT_CABLE = new BlockPos(2, 2, 2);
    private static final BlockPos LEFT = new BlockPos(1, 2, 2);
    private static final BlockPos RIGHT_CABLE = new BlockPos(4, 2, 2);
    private static final BlockPos RIGHT = new BlockPos(5, 2, 2);
    private static final BlockPos AT_LEFT = new BlockPos(1, 2, 4);
    private static final BlockPos AT_RIGHT = new BlockPos(5, 2, 4);
    private static final BlockPos AWAY = new BlockPos(1, 2, 30);

    private static PhoneStatus status(GameTestHelper helper, BlockPos pos) {
        var phones = Network.engine(helper).phones();
        return phones.status(phones.hostId(Network.pos(helper, pos)));
    }

    private static Optional<ActiveCall> callAt(GameTestHelper helper, BlockPos pos) {
        var node = Network.pos(helper, pos);
        return Network.engine(helper).phones().activeCalls().stream()
                .filter(c -> node.equals(c.first().phone()) || node.equals(c.second().phone())).findFirst();
    }

    private static String address(GameTestHelper helper, BlockPos pos) {
        var info = Network.engine(helper).builtinHost(Network.pos(helper, pos)).interfaces().getFirst();
        helper.assertTrue(info.address() != null, "the phone at " + pos + " has no address: " + info.reason());
        return info.address().address().toString();
    }

    private static boolean ringing(GameTestHelper helper, BlockPos pos) {
        return helper.getBlockState(pos).getValue(DeviceStates.CALL) == DeviceStates.Call.RINGING;
    }

    private static void expect(GameTestHelper helper, BlockPos pos, PhoneState state) {
        var status = status(helper, pos);
        helper.assertTrue(status.state() == state, "phone at " + pos + " is " + status);
    }

    private static boolean voiceSpeaker(GameTestHelper helper, BlockPos pos) {
        var phones = Network.engine(helper).phones();
        return dev.trunkline.mod.voice.VoiceBridge.get().speaker(phones.hostId(Network.pos(helper, pos)));
    }

    private static PhoneAction.SetNumber number(String number) {
        return new PhoneAction.SetNumber(number, "", "", "", "");
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 3000)
    public void playersCallEachOtherAndWalkingAwayClosesTheMicrophone(GameTestHelper helper) {
        var alice = Players.join(helper, "alice", AT_LEFT);
        var bob = Players.join(helper, "bob", AT_RIGHT);
        Devices.place(helper, ROUTER, ModContent.ROUTER, alice);
        helper.setBlock(LEFT_CABLE, ModContent.COPPER_CABLE);
        helper.setBlock(RIGHT_CABLE, ModContent.COPPER_CABLE);
        Devices.place(helper, LEFT, ModContent.PHONE, alice);
        Devices.place(helper, RIGHT, ModContent.PHONE, bob);
        var call = new String[1];

        helper.startSequence()
                .thenWaitUntil(() -> {
                    address(helper, LEFT);
                    address(helper, RIGHT);
                })
                .thenExecute(() -> {
                    // Only the owner sets a number; anyone may use the phone.
                    bob.standAt(helper, AT_LEFT);
                    var view = Devices.open(helper, bob, LEFT);
                    helper.assertTrue(view != null && !view.manage(), "a stranger's view of a phone");
                    helper.assertTrue(!Devices.act(helper, bob, LEFT, number("999")).ok(), "stranger set a number");
                    bob.standAt(helper, AT_RIGHT);
                    helper.assertTrue(Devices.open(helper, alice, LEFT).manage(), "the owner cannot manage");
                    helper.assertTrue(Devices.act(helper, alice, LEFT, number("101")).ok(), "setup");
                    helper.assertTrue(Devices.act(helper, alice, LEFT,
                            new PhoneAction.Dial("ip:" + address(helper, RIGHT))).ok(), "dial");
                })
                .thenWaitUntil(() -> {
                    expect(helper, RIGHT, PhoneState.RINGING_IN);
                    helper.assertTrue(ringing(helper, RIGHT), "the block does not ring");
                    helper.assertTrue(!ringing(helper, LEFT), "the caller's block rings");
                    helper.assertTrue(helper.getBlockState(RIGHT).getLightEmission() > 0, "no light");
                })
                .thenExecute(() -> {
                    var view = Devices.open(helper, bob, RIGHT);
                    helper.assertTrue(view.call().present() && !view.call().outgoing(), "nothing to answer");
                    helper.assertTrue(!Devices.act(helper, bob, RIGHT,
                            new PhoneAction.Answer("00000000-0000-0000-0000-000000000000")).ok(),
                            "answered a call that was never shown");
                    helper.assertTrue(callAt(helper, RIGHT).isEmpty(), "active before answering");
                    call[0] = status(helper, RIGHT).callId();
                    helper.assertTrue(Devices.act(helper, bob, RIGHT, new PhoneAction.Answer(call[0])).ok(), "answer");
                })
                .thenWaitUntil(() -> {
                    var active = callAt(helper, RIGHT);
                    helper.assertTrue(active.isPresent() && active.get().consented(), "not consented: " + active);
                    helper.assertTrue(!ringing(helper, RIGHT), "still ringing");
                    var phones = Network.engine(helper).phones();
                    var service = Network.service(helper);
                    helper.assertTrue(bob.getUUID().equals(service.phones()
                            .playerOf(phones.hostId(Network.pos(helper, RIGHT)))), "who is on the right phone");
                })
                .thenExecute(() -> {
                    // Someone else at the same phone cannot take the call over.
                    var eve = Players.join(helper, "eve", AT_RIGHT);
                    Devices.open(helper, eve, RIGHT);
                    helper.assertTrue(!Devices.act(helper, eve, RIGHT, new PhoneAction.Resume(call[0])).ok(), "taken over");
                    helper.assertTrue(!Devices.act(helper, eve, RIGHT, new PhoneAction.Mute(call[0], true)).ok(), "muted by a stranger");
                    helper.assertTrue(!Devices.act(helper, eve, RIGHT, new PhoneAction.Speaker(call[0], true)).ok(), "speaker switched by a stranger");
                    eve.leave();
                    bob.standAt(helper, AWAY);
                })
                .thenWaitUntil(() -> {
                    var active = callAt(helper, RIGHT);
                    helper.assertTrue(active.isPresent() && !active.get().consented(),
                            "the microphone stayed open: " + active);
                })
                .thenExecute(() -> {
                    bob.standAt(helper, AT_RIGHT);
                    var view = Devices.open(helper, bob, RIGHT);
                    helper.assertTrue(view.call().callId().equals(call[0]) && !view.call().consented(), "nothing to resume");
                    helper.assertTrue(Devices.act(helper, bob, RIGHT, new PhoneAction.Resume(call[0])).ok(), "resume");
                    helper.assertTrue(callAt(helper, RIGHT).orElseThrow().consented(), "not resumed");
                    helper.assertTrue(Devices.act(helper, bob, RIGHT, new PhoneAction.Speaker(call[0], true)).ok(),
                            "speaker");
                    var entity = (DeviceBlockEntity) helper.getLevel().getBlockEntity(helper.absolutePos(RIGHT));
                    helper.assertTrue(entity.speaker(), "speaker not on");
                    // The voice layer only switches the speaker of a phone somebody has picked up.
                    helper.assertTrue(voiceSpeaker(helper, RIGHT), "the voice layer was not told who picked up");
                    helper.assertTrue(Devices.act(helper, bob, RIGHT, new PhoneAction.Mute(call[0], true)).ok()
                            && status(helper, RIGHT).muted(), "mute");
                    bob.standAt(helper, AWAY);
                })
                .thenWaitUntil(() -> helper.assertTrue(!voiceSpeaker(helper, RIGHT), "audio not released"))
                // Longer than a call is parked for.
                .thenIdle(dev.trunkline.mod.phone.PhoneManager.PARK_TICKS + 40)
                .thenWaitUntil(() -> {
                    helper.assertTrue(callAt(helper, RIGHT).isEmpty(), "the abandoned call was not ended");
                    helper.assertTrue(status(helper, LEFT).state() != PhoneState.ACTIVE, "caller still in the call");
                })
                .thenExecute(() -> {
                    // A second call, declined, and a third, hung up by breaking the phone.
                    bob.standAt(helper, AT_RIGHT);
                    Devices.open(helper, alice, LEFT);
                    helper.assertTrue(Devices.act(helper, alice, LEFT,
                            new PhoneAction.Dial("ip:" + address(helper, RIGHT))).ok(), "second dial");
                })
                .thenWaitUntil(() -> expect(helper, RIGHT, PhoneState.RINGING_IN))
                .thenExecute(() -> {
                    Devices.open(helper, bob, RIGHT);
                    helper.assertTrue(Devices.act(helper, bob, RIGHT,
                            new PhoneAction.Decline(status(helper, RIGHT).callId())).ok(),
                            "decline");
                })
                .thenWaitUntil(() -> helper.assertTrue(status(helper, LEFT).state() != PhoneState.RINGING_OUT
                        && status(helper, LEFT).state() != PhoneState.DIALING, "caller: " + status(helper, LEFT)))
                .thenExecute(() -> {
                    alice.leave();
                    bob.leave();
                    Network.clear(helper, LEFT, LEFT_CABLE, ROUTER, RIGHT_CABLE, RIGHT);
                    helper.assertTrue(Network.node(helper, LEFT) == null, "node left behind");
                })
                .thenSucceed();
    }
}
