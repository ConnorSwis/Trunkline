package dev.trunkline.mod.voice.svc;

import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiolistener.PlayerAudioListener;
import de.maxhenkel.voicechat.api.audiosender.AudioSender;
import de.maxhenkel.voicechat.api.packets.LocationalSoundPacket;
import de.maxhenkel.voicechat.api.packets.SoundPacket;
import de.maxhenkel.voicechat.api.packets.StaticSoundPacket;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.mod.voice.CallRig;
import dev.trunkline.mod.voice.VoiceBridge;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

/**
 * The real Simple Voice Chat server: synthetic frames go in through its {@code AudioSender} (which raises the
 * real microphone event) and are read back with its {@code PlayerAudioListener}s. No client, microphone,
 * network socket or human voice is involved, so playback itself is not tested.
 */
public final class VoiceScenario {
    private static final class Person {
        ServerPlayer player;
        AudioSender sender;
        PlayerAudioListener listener;
        final List<SoundPacket> heard = new ArrayList<>();

        UUID id() {
            return player.getUUID();
        }
    }

    private final CallRig rig;
    private VoicechatServerApi api;
    private Person alice, bob, carol;
    private byte[] tone;
    private String call;

    private VoiceScenario(CallRig rig) {
        this.rig = rig;
    }

    public static void run(CallRig rig) {
        new VoiceScenario(rig).sequence();
    }

    private void check(boolean condition, String message) {
        rig.helper.assertTrue(condition, message);
    }

    private Person join(double east) {
        var person = new Person();
        person.player = rig.player(east);
        var connection = api.getConnectionOf(person.id());
        check(connection != null, "the voice mod does not know the player");
        connection.setConnected(true);
        person.sender = api.createAudioSender(connection);
        check(api.registerAudioSender(person.sender), "audio sender refused");
        person.listener = api.playerAudioListenerBuilder().setPlayer(person.id())
                .setPacketListener(person.heard::add).build();
        check(api.registerAudioListener(person.listener), "audio listener refused");
        return person;
    }

    private void leave(Person person) {
        api.unregisterAudioListener(person.listener);
        api.unregisterAudioSender(person.sender);
        rig.helper.getLevel().getServer().getPlayerList().remove(person.player);
    }

    private void setup() {
        check(VoicePlugin.relay() != null, "the voice mod server did not start");
        api = VoicePlugin.relay().api();
        short[] pcm = new short[960];
        for (int i = 0; i < pcm.length; i++) pcm[i] = (short) (8000 * Math.sin(2 * Math.PI * 440 * i / 48000));
        var encoder = api.createEncoder();
        tone = encoder.encode(pcm);
        encoder.close();
        alice = join(0);
        bob = join(500);
        carol = join(3);
        rig.givePocket(alice.player, CallRig.ALICE_PHONE);
        rig.givePocket(bob.player, CallRig.BOB_PHONE);
        check(api.getVolumeCategories().stream().filter(c -> c.getId().startsWith("phone")).count() == 2,
                "volume categories");
    }

    private void say(Person speaker, byte[] frame) {
        for (var person : List.of(alice, bob, carol)) person.heard.clear();
        check(speaker.sender.send(frame), "the frame was not sent");
    }

    private static List<SoundPacket> phone(Person person) {
        return person.heard.stream().filter(p -> "phone".equals(p.getCategory())).toList();
    }

    private void expectPhoneAudio(Person from, Person to) {
        say(from, tone);
        var packets = phone(to);
        check(packets.size() == 1, "expected one phone packet, got " + packets.size());
        var packet = packets.getFirst();
        check(packet instanceof StaticSoundPacket, "not a static packet");
        check(Arrays.equals(packet.getOpusEncodedData(), tone), "the audio changed on the way");
        check(packet.getSender().equals(from.id()) && !packet.getChannelId().equals(from.id()), "sender or channel");
        var decoder = api.createDecoder();
        short[] samples = decoder.decode(packet.getOpusEncodedData());
        decoder.close();
        int peak = 0;
        for (short sample : samples) peak = Math.max(peak, Math.abs(sample));
        check(samples.length == 960 && peak > 4000, "the tone did not arrive: peak " + peak);
    }

    private void expectNoPhoneAudio(Person from) {
        say(from, tone);
        for (var person : List.of(alice, bob, carol)) {
            check(person.heard.stream().noneMatch(p -> p.getCategory() != null), "phone audio was relayed");
        }
    }

    private void dial(String address, int callee) {
        call = rig.engine.phones().dial(CallRig.ALICE_PHONE, "ip:" + address, true);
        check(rig.state(callee) != PhoneState.ACTIVE, "active before it was answered");
    }

    private void answerBob() {
        check(rig.engine.phones().answer(CallRig.BOB_PHONE, call), "answer");
        check(VoiceBridge.get().pickUp(CallRig.ALICE_PHONE, call, alice.id(), null), "Alice could not pick up");
        check(VoiceBridge.get().pickUp(CallRig.BOB_PHONE, call, bob.id(), null), "Bob could not pick up");
    }

    private void bothIdle(int other) {
        rig.expect(CallRig.ALICE_PHONE, PhoneState.IDLE);
        rig.expect(other, PhoneState.IDLE);
    }

    private void sequence() {
        rig.helper.startSequence()
                .thenIdle(5)
                .thenExecute(this::setup)
                .thenExecute(() -> dial("10.44.0.2", CallRig.BOB_PHONE))
                .thenWaitUntil(() -> rig.expect(CallRig.BOB_PHONE, PhoneState.RINGING_IN))
                .thenExecute(() -> {
                    check(VoiceBridge.get().pickUp(CallRig.ALICE_PHONE, call, alice.id(), null), "pick up");
                    expectNoPhoneAudio(alice);
                    answerBob();
                })
                .thenWaitUntil(() -> rig.expect(CallRig.ALICE_PHONE, PhoneState.ACTIVE))
                .thenIdle(3)
                .thenExecute(() -> {
                    expectPhoneAudio(alice, bob);
                    // Carol stands by Alice: she hears her in the room, as without a call, and nothing by phone.
                    check(carol.heard.size() == 1 && carol.heard.getFirst().getCategory() == null,
                            "proximity chat was disturbed: " + carol.heard.size());
                    expectPhoneAudio(bob, alice);
                    expectNoPhoneAudio(carol);
                    say(alice, new byte[0]);
                    check(phone(bob).size() == 1 && phone(bob).getFirst().getOpusEncodedData().length == 0,
                            "end of talk was not forwarded");
                    rig.stand(bob.player, 6);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    say(alice, tone);
                    check(phone(bob).isEmpty() && bob.heard.size() == 1, "double audio for callers side by side");
                    rig.stand(bob.player, 500);
                    rig.cutCable();
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    rig.expect(CallRig.ALICE_PHONE, PhoneState.ACTIVE);
                    expectNoPhoneAudio(alice);
                    rig.repairCable();
                })
                // Added cables are worked out once building pauses for 4 ticks (internet contract section 4).
                .thenIdle(6)
                .thenExecute(() -> {
                    expectPhoneAudio(alice, bob);
                    rig.engine.phones().hangup(CallRig.BOB_PHONE);
                    expectNoPhoneAudio(alice);
                })
                .thenWaitUntil(() -> bothIdle(CallRig.BOB_PHONE))
                // Death ends the call.
                .thenExecute(() -> dial("10.44.0.2", CallRig.BOB_PHONE))
                .thenWaitUntil(() -> rig.expect(CallRig.BOB_PHONE, PhoneState.RINGING_IN))
                .thenExecute(this::answerBob)
                .thenWaitUntil(() -> rig.expect(CallRig.ALICE_PHONE, PhoneState.ACTIVE))
                .thenIdle(3)
                .thenExecute(() -> {
                    expectPhoneAudio(alice, bob);
                    bob.player.kill();
                    expectNoPhoneAudio(alice);
                })
                .thenWaitUntil(() -> bothIdle(CallRig.BOB_PHONE))
                // A call to the phone block, then speakerphone.
                .thenExecute(() -> {
                    leave(bob);
                    rig.stand(alice.player, 500);
                    bob = join(2);
                    dial("10.44.0.9", rig.deskPhone);
                })
                .thenWaitUntil(() -> rig.expect(rig.deskPhone, PhoneState.RINGING_IN))
                .thenExecute(() -> {
                    check(rig.engine.phones().answer(rig.deskPhone, call), "answer at the desk");
                    check(VoiceBridge.get().pickUp(CallRig.ALICE_PHONE, call, alice.id(), null), "pick up");
                    check(VoiceBridge.get().pickUp(rig.deskPhone, call, bob.id(), rig.desk), "desk pick up");
                })
                .thenWaitUntil(() -> rig.expect(CallRig.ALICE_PHONE, PhoneState.ACTIVE))
                .thenIdle(3)
                .thenExecute(() -> {
                    expectPhoneAudio(alice, bob);
                    check(VoiceBridge.get().setSpeaker(rig.deskPhone, bob.id(), true), "speaker");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    say(alice, tone);
                    for (var near : List.of(bob, carol)) {
                        check(near.heard.size() == 1, "speaker packets: " + near.heard.size());
                        var packet = near.heard.getFirst();
                        check(packet instanceof LocationalSoundPacket, "not from a place");
                        var locational = (LocationalSoundPacket) packet;
                        check("phone_speaker".equals(packet.getCategory()) && locational.getDistance() == 12,
                                "speaker category or range");
                        check(Arrays.equals(packet.getOpusEncodedData(), tone), "speaker audio changed");
                        check(Math.abs(locational.getPosition().getX() - (rig.desk.x() + 0.5)) < 0.01, "position");
                    }
                    // Alice leaves the server: that ends the call.
                    leave(alice);
                })
                .thenWaitUntil(() -> rig.expect(rig.deskPhone, PhoneState.IDLE))
                .thenExecute(() -> {
                    say(bob, tone);
                    check(phone(carol).isEmpty(), "audio after the call");
                    leave(bob);
                    leave(carol);
                    rig.clear();
                })
                .thenSucceed();
    }
}
