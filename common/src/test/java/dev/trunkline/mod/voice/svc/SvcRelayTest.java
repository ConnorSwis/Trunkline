package dev.trunkline.mod.voice.svc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import de.maxhenkel.voicechat.api.Group;
import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetLimits;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.mod.voice.VoiceBackend;
import dev.trunkline.mod.voice.VoiceService;
import dev.trunkline.mod.voice.VoiceWorld;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Real telephones on a real engine, the real voice layer and relay, and faked voice mod interfaces. All audio is
 * synthetic Opus: no human voice and no voice mod is involved here.
 */
class SvcRelayTest {
    /** One 20 ms Opus frame of silence. */
    private static final byte[] SILENCE = { (byte) 0xF8, (byte) 0xFF, (byte) 0xFE };
    /** One 20 ms Opus frame of a 440 Hz sine at 48 kHz mono, encoded with Concentus 1.0.1 (decoded peak 7943). */
    private static final byte[] TONE = Base64.getDecoder().decode(
            "eIF7xhE1XJqC91KR/Vi47EEPbz5AE/45e7aTncb2DLj/k1rxFGY05aaG6OLOPNhLEqd3ZIhxNXAvnzwgjsQXyWH/umUzMBPefB+Y"
                    + "qG4+33cjR3afDjd9wKIuS6zDXZX/xThHdt+xqddQ+I2iMMmkfTujxmuIMoqZ/bDKoxTS96WyCvM2feQbUhCJLyTTnTGmBb55UU/r"
                    + "gm72GnUlChqM");
    private static final byte[] END = {};

    private static final UUID ALICE = new UUID(1, 1);
    private static final UUID BOB = new UUID(2, 2);
    private static final UUID CAROL = new UUID(3, 3);
    /** The computers' ids: their phones stand for pocket computers. */
    private static final int ALICE_PHONE = 1, BOB_PHONE = 2;
    private static final int CELL = dev.trunkline.core.phone.Phones.HANDHELD_HOSTS + 1;
    private static final NodePos DESK = new NodePos("minecraft:overworld", 2, 0, 1);

    private final NetEngine engine = new NetEngine(new NetLimits(), 7, (host, name, args) -> { });
    private final FakeVoice voice = new FakeVoice();
    private final Map<UUID, VoiceWorld.Where> players = new HashMap<>();
    private final Set<UUID> pockets = new HashSet<>();
    /** Pocket computers of the further players in the tests with several calls. */
    private final Map<UUID, Integer> extra = new HashMap<>();
    private VoiceBackend backend;
    private VoiceService service;
    private SvcRelay relay;
    private long tick;

    private final VoiceWorld world = new VoiceWorld() {
        @Override
        public Map<UUID, Where> players() {
            return players;
        }

        @Override
        public boolean carriesPocket(UUID player, int computerId) {
            return pockets.contains(player) && (computerId == (player.equals(ALICE) ? ALICE_PHONE : BOB_PHONE)
                    || computerId == CELL && player.equals(CAROL))
                    || extra.getOrDefault(player, -1) == computerId;
        }

        @Override
        public Object level(String dim) {
            return dim;
        }
    };

    private static NodePos at(int x) {
        return new NodePos("minecraft:overworld", x, 0, 0);
    }

    private void address(HostStack host, int last) {
        host.configureStatic("eth0", Cidr.parse("10.0.1." + last + "/24"), null, List.of());
    }

    @BeforeEach
    void build() {
        for (int x = 1; x <= 3; x++) engine.put(NodeSpec.cable(at(x), Medium.COPPER));
        for (int id : new int[] { ALICE_PHONE, BOB_PHONE }) {
            var nic = at(id == ALICE_PHONE ? 0 : 4);
            engine.put(NodeSpec.device(nic, NodeKind.NIC));
            engine.attachNic(id, "eth0", nic);
            engine.host(id).start();
            address(engine.host(id), id);
        }
        service = new VoiceService(engine, world, () -> backend, true);
        relay = new SvcRelay(voice.api, () -> service.snapshot());
        backend = relay;
        for (var player : List.of(ALICE, BOB, CAROL)) voice.connections.put(player, new FakeVoice.Connection());
        pockets.add(ALICE);
        pockets.add(BOB);
        stand(ALICE, 0);
        stand(BOB, 1000);
        stand(CAROL, 5);
        engine.phones().configure(ALICE_PHONE, new PhoneConfig("100", null, null, null, null));
        engine.phones().configure(BOB_PHONE, new PhoneConfig("200", null, null, null, null));
        tick(40);
    }

    private void stand(UUID player, double x) {
        players.put(player, new VoiceWorld.Where("minecraft:overworld", x, 0, 0, true));
    }

    private void tick(int count) {
        for (int i = 0; i < count; i++) {
            engine.tick(++tick);
            service.tick();
        }
    }

    private void until(BooleanSupplier condition) {
        for (int i = 0; i < 300; i++) {
            if (condition.getAsBoolean()) return;
            tick(1);
        }
        fail("condition not met");
    }

    private PhoneState state(int host) {
        return engine.phones().status(host).state();
    }

    /** Alice rings Bob's address and Bob answers; nobody is picked up in the voice layer yet. */
    private String connect(int callee, int calleeAddress, boolean aliceByHuman) {
        var id = engine.phones().dial(ALICE_PHONE, "ip:10.0.1." + calleeAddress, aliceByHuman);
        until(() -> state(callee) == PhoneState.RINGING_IN);
        assertTrue(engine.phones().answer(callee, id));
        until(() -> engine.phones().activeCalls().size() == 1);
        return id;
    }

    private String talking() {
        var id = connect(BOB_PHONE, 2, true);
        assertTrue(service.pickUp(ALICE_PHONE, id, ALICE, null));
        assertTrue(service.pickUp(BOB_PHONE, id, BOB, null));
        tick(1);
        return id;
    }

    private void say(UUID speaker, byte[] frame) {
        relay.onMicrophone(voice.event(speaker, frame, false));
    }

    /** What one microphone frame from {@code speaker} puts on the voice mod's wire. */
    private List<FakeVoice.Sent> relayed(UUID speaker, byte[] frame) {
        voice.sent.clear();
        say(speaker, frame);
        return List.copyOf(voice.sent);
    }

    private void silent(UUID speaker) {
        assertEquals(List.of(), relayed(speaker, TONE));
        assertEquals(List.of(), relayed(speaker, SILENCE));
    }

    @Test
    void bothDirectionsCarryTheFramesOnFreshChannels() {
        talking();
        var channels = new HashSet<UUID>();
        for (var pair : new UUID[][] { { ALICE, BOB }, { BOB, ALICE } }) {
            UUID channel = null;
            for (var frame : new byte[][] { TONE, SILENCE, END }) {
                var out = relayed(pair[0], frame);
                assertEquals(1, out.size());
                var packet = out.getFirst();
                assertEquals(pair[1], packet.listener());
                assertEquals(pair[0], packet.sender());
                assertEquals("phone", packet.category());
                assertArrayEquals(frame, packet.data());
                assertNotEquals(pair[0], packet.channel());
                if (channel != null) assertEquals(channel, packet.channel(), "one channel per speaker and call");
                channel = packet.channel();
            }
            channels.add(channel);
        }
        assertEquals(2, channels.size());
        assertEquals(0, voice.cancelled, "proximity chat must not be suppressed");
    }

    @Test
    void theNextCallGetsNewChannels() {
        talking();
        var first = relayed(ALICE, TONE).getFirst().channel();
        engine.phones().hangup(ALICE_PHONE);
        until(() -> state(BOB_PHONE) == PhoneState.IDLE && state(ALICE_PHONE) == PhoneState.IDLE);
        talking();
        assertNotEquals(first, relayed(ALICE, TONE).getFirst().channel());
    }

    @Test
    void nothingIsRelayedWhileRinging() {
        var id = engine.phones().dial(ALICE_PHONE, "ip:10.0.1.2", true);
        until(() -> state(BOB_PHONE) == PhoneState.RINGING_IN);
        assertTrue(service.pickUp(ALICE_PHONE, id, ALICE, null));
        assertFalse(service.pickUp(BOB_PHONE, id, BOB, null), "not answered: no consent");
        tick(1);
        silent(ALICE);
        silent(BOB);
    }

    @Test
    void nothingIsRelayedWithoutBothHumans() {
        var id = connect(BOB_PHONE, 2, false);
        assertFalse(service.pickUp(ALICE_PHONE, id, ALICE, null), "a program dialled");
        assertTrue(service.pickUp(BOB_PHONE, id, BOB, null));
        tick(2);
        silent(ALICE);
        silent(BOB);
        assertTrue(engine.phones().confirm(ALICE_PHONE, id));
        tick(1);
        silent(ALICE);
        silent(BOB);
        assertTrue(service.pickUp(ALICE_PHONE, id, ALICE, null));
        tick(1);
        assertEquals(1, relayed(ALICE, TONE).size());
        assertEquals(1, relayed(BOB, TONE).size());
        engine.phones().revokeConsent(BOB_PHONE, id);
        silent(ALICE);
        tick(1);
        silent(BOB);
    }

    @Test
    void thirdPartiesNeitherSendNorReceive() {
        talking();
        silent(CAROL);
        assertFalse(relayed(ALICE, TONE).stream().anyMatch(p -> p.listener().equals(CAROL)));
        assertFalse(service.pickUp(ALICE_PHONE, "00000000-0000", CAROL, null));
        assertFalse(service.pickUp(ALICE_PHONE, engine.phones().status(ALICE_PHONE).callId(), CAROL, null),
                "Carol does not carry that computer");
    }

    @Test
    void hangingUpStopsAtOnce() {
        talking();
        engine.phones().hangup(BOB_PHONE);
        // No tick in between: the status observer has already taken the routes away.
        silent(ALICE);
        silent(BOB);
    }

    @Test
    void muteWithholdsOneVoiceButEndsItsStream() {
        talking();
        var channel = relayed(ALICE, TONE).getFirst().channel();
        engine.phones().mute(ALICE_PHONE, true);
        silent(ALICE);
        var end = relayed(ALICE, END);
        assertEquals(1, end.size());
        assertEquals(channel, end.getFirst().channel());
        assertEquals(1, relayed(BOB, TONE).size(), "the muted side still listens");
        tick(1);
        silent(ALICE);
        engine.phones().mute(ALICE_PHONE, false);
        tick(1);
        assertEquals(channel, relayed(ALICE, TONE).getFirst().channel());
    }

    @Test
    void aCutCableStopsAudioBeforeTheCallTimesOut() {
        talking();
        engine.remove(at(2));
        tick(1);
        assertEquals(PhoneState.ACTIVE, state(ALICE_PHONE), "the core has not noticed yet");
        silent(ALICE);
        silent(BOB);
        engine.put(NodeSpec.cable(at(2), Medium.COPPER));
        tick(5); // added cables are worked out once building pauses for 4 ticks (internet contract section 4)
        assertEquals(1, relayed(ALICE, TONE).size());
    }

    private void assertCallEnded() {
        silent(ALICE);
        silent(BOB);
        until(() -> state(ALICE_PHONE) != PhoneState.ACTIVE && state(BOB_PHONE) != PhoneState.ACTIVE);
    }

    @Test
    void deathEndsTheCall() {
        talking();
        service.playerLost(BOB);
        assertCallEnded();
    }

    @Test
    void aPlayerWhoLeftOrIsASpectatorEndsTheCall() {
        talking();
        players.put(BOB, new VoiceWorld.Where("minecraft:overworld", 1000, 0, 0, false));
        tick(1);
        assertCallEnded();
        stand(BOB, 1000);
        until(() -> state(ALICE_PHONE) == PhoneState.IDLE && state(BOB_PHONE) == PhoneState.IDLE);
        talking();
        players.remove(ALICE);
        tick(1);
        assertCallEnded();
    }

    @Test
    void losingThePocketComputerEndsTheCall() {
        talking();
        pockets.remove(ALICE);
        tick(1);
        assertCallEnded();
    }

    @Test
    void aVoiceModThatIsOffOrDisconnectedReceivesAndSendsNothing() {
        talking();
        voice.connections.get(BOB).disabled = true;
        silent(ALICE);
        silent(BOB);
        voice.connections.get(BOB).disabled = false;
        voice.connections.get(BOB).connected = false;
        silent(ALICE);
        silent(BOB);
        tick(1);
        assertEquals("disconnected", engine.phones().voiceStatusOf(BOB_PHONE));
        assertEquals("ready", engine.phones().voiceStatusOf(ALICE_PHONE));
        voice.connections.get(BOB).connected = true;
        tick(1);
        assertEquals("ready", engine.phones().voiceStatusOf(BOB_PHONE));
        assertEquals(1, relayed(ALICE, TONE).size());
        backend = null;
        tick(1);
        silent(ALICE);
        assertEquals("disconnected", engine.phones().voiceStatusOf(BOB_PHONE));
    }

    @Test
    void withoutAVoiceModTheStatusSaysSo() {
        new VoiceService(engine, world, () -> null, false);
        assertEquals("no_voice_mod", engine.phones().voiceStatusOf(ALICE_PHONE));
    }

    @Test
    void callersWhoHearEachOtherAreNotPlayedTwice() {
        talking();
        stand(BOB, 20);
        tick(1);
        silent(ALICE);
        silent(BOB);
        assertEquals(1, relayed(ALICE, END).size(), "end of talk still resets the phone channel");

        // Same coordinates in another dimension are not near.
        players.put(BOB, new VoiceWorld.Where("minecraft:the_nether", 20, 0, 0, true));
        tick(1);
        assertEquals(1, relayed(ALICE, TONE).size());
        stand(BOB, 30);
        tick(1);
        silent(ALICE);
        voice.sent.clear();
        relay.onMicrophone(voice.event(ALICE, TONE, true));
        assertEquals(1, voice.sent.size(), "a whisper does not carry 30 blocks, so the phone plays it");

        // A closed group takes the speaker out of proximity chat, so the phone has to carry the voice.
        var group = FakeVoice.group(UUID.randomUUID(), Group.Type.NORMAL);
        voice.connections.get(ALICE).group = group;
        assertEquals(1, relayed(ALICE, TONE).size());
        // Unless the listener is in that group and hears it there.
        voice.connections.get(BOB).group = group;
        silent(ALICE);
        voice.connections.get(ALICE).group = null;
        voice.connections.get(BOB).group = FakeVoice.group(UUID.randomUUID(), Group.Type.ISOLATED);
        assertEquals(1, relayed(ALICE, TONE).size(), "an isolated listener hears no proximity chat");
    }

    @Test
    void thePhoneBlockHandsetNeedsItsUserNearby() {
        var block = deskPhone();
        var id = connect(block, 9, true);
        stand(BOB, 100);
        assertFalse(service.pickUp(block, id, BOB, DESK), "too far from the block");
        assertFalse(service.pickUp(block, id, BOB, null), "a block phone is not a pocket computer");
        stand(BOB, 4);
        stand(ALICE, 1000);
        assertTrue(service.pickUp(block, id, BOB, DESK));
        assertTrue(service.pickUp(ALICE_PHONE, id, ALICE, null));
        tick(1);
        assertEquals(BOB, relayed(ALICE, TONE).getFirst().listener());
        players.put(BOB, new VoiceWorld.Where("minecraft:the_nether", 4, 0, 0, true));
        tick(1);
        silent(ALICE);
        until(() -> state(block) != PhoneState.ACTIVE && state(ALICE_PHONE) != PhoneState.ACTIVE);
    }

    @Test
    void aCellphoneSpeakerSoundsWhereverItsHolderStands() {
        var side = new NodePos("minecraft:overworld", 2, 1, 0);
        engine.put(NodeSpec.device(side, NodeKind.NIC));
        engine.attachNic(CELL, "eth0", side);
        engine.host(CELL).start();
        address(engine.host(CELL), 9);
        engine.phones().configure(CELL, new PhoneConfig("300", null, null, null, null));
        pockets.add(CAROL);
        stand(CAROL, 500);
        tick(40);
        var id = connect(CELL, 9, true);
        assertTrue(service.pickUp(CELL, id, CAROL, null));
        assertTrue(service.pickUp(ALICE_PHONE, id, ALICE, null));
        tick(1);
        assertFalse(service.setSpeaker(CELL, ALICE, true), "only the holder");
        assertTrue(service.setSpeaker(CELL, CAROL, true));
        tick(1);
        assertEquals(List.of(), relayed(ALICE, TONE), "nothing straight to the holder");
        assertArrayEquals(new double[] { 500.5, 1.5, 0.5 }, voice.speakers.getLast().position);
        stand(CAROL, 800);
        tick(1);
        relayed(ALICE, TONE);
        assertArrayEquals(new double[] { 800.5, 1.5, 0.5 }, voice.speakers.getLast().position);
    }

    private int deskPhone() {
        engine.put(NodeSpec.device(DESK, NodeKind.PHONE));
        // The cable runs along z=0, so the desk at z=1 touches it.
        int block = engine.phones().hostId(DESK);
        address(engine.host(block), 9);
        engine.phones().configure(block, new PhoneConfig("900", null, null, null, null));
        tick(40);
        return block;
    }

    @Test
    void speakerphonePlaysAtTheBlockInsteadOfInTheHoldersEars() {
        var block = deskPhone();
        var id = connect(block, 9, true);
        stand(BOB, 3);
        stand(ALICE, 1000);
        stand(CAROL, 990);
        assertTrue(service.pickUp(block, id, BOB, DESK));
        assertTrue(service.pickUp(ALICE_PHONE, id, ALICE, null));
        tick(1);
        var before = relayed(ALICE, TONE).getFirst().channel();
        assertFalse(service.setSpeaker(block, CAROL, true), "only the holder");
        assertFalse(service.setSpeaker(ALICE_PHONE, ALICE, true), "only a phone block has a speaker");
        assertTrue(service.setSpeaker(block, BOB, true));
        silent(ALICE);
        tick(1);

        assertEquals(List.of(), relayed(ALICE, TONE), "nothing straight to the holder");
        say(ALICE, END);
        assertEquals(1, voice.speakers.size());
        var speaker = voice.speakers.getFirst();
        assertEquals(1, speaker.audio.size());
        assertArrayEquals(TONE, speaker.audio.getFirst());
        assertEquals(1, speaker.flushes);
        assertEquals("phone_speaker", speaker.category);
        assertEquals(12f, speaker.distance);
        assertArrayEquals(new double[] { 2.5, 0.5, 1.5 }, speaker.position);
        assertTrue(speaker.filter.test(FakeVoice.player(BOB)));
        assertFalse(speaker.filter.test(FakeVoice.player(ALICE)), "no echo to the talker");
        assertFalse(speaker.filter.test(FakeVoice.player(CAROL)), "Carol stands next to Alice already");
        stand(CAROL, 5);
        tick(1);
        assertTrue(speaker.filter.test(FakeVoice.player(CAROL)));
        stand(CAROL, 30);
        tick(1);
        assertFalse(speaker.filter.test(FakeVoice.player(CAROL)), "out of the speaker's range");
        // The holder still talks into the handset.
        assertEquals(ALICE, relayed(BOB, TONE).getFirst().listener());

        assertTrue(service.setSpeaker(block, BOB, false));
        tick(1);
        assertNotEquals(before, relayed(ALICE, TONE).getFirst().channel(), "the old channel may be stale");
        assertEquals(1, speaker.audio.size());

        engine.remove(DESK);
        silent(ALICE);
        tick(1);
        silent(BOB);
    }

    private static final UUID DAVE = new UUID(4, 4);

    /** A computer phone at 10.0.1.{id}, held by {@code player}, who stands far from everybody. */
    private void another(int id, UUID player) {
        var nic = new NodePos("minecraft:overworld", id - 2, 0, -1);
        engine.put(NodeSpec.device(nic, NodeKind.NIC));
        engine.attachNic(id, "eth0", nic);
        engine.host(id).start();
        address(engine.host(id), id);
        engine.phones().configure(id, new PhoneConfig("" + id * 100, null, null, null, null));
        extra.put(player, id);
        voice.connections.put(player, new FakeVoice.Connection());
        stand(player, id * 1000);
        tick(2);
    }

    /** Alice calls {@code phone} (holding what she had), it answers, both are picked up. */
    private String call(int phone, UUID player) {
        for (var c : engine.phones().calls(ALICE_PHONE)) engine.phones().hold(ALICE_PHONE, c.callId());
        var id = engine.phones().dial(ALICE_PHONE, "ip:10.0.1." + phone, true);
        until(() -> state(phone) == PhoneState.RINGING_IN);
        assertTrue(engine.phones().answer(phone, id));
        assertTrue(service.pickUp(ALICE_PHONE, id, ALICE, null));
        assertTrue(service.pickUp(phone, id, player, null));
        tick(10);
        return id;
    }

    /** Who receives a frame of {@code speaker}: never the speaker. */
    private Set<UUID> heardBy(UUID speaker) {
        var out = new HashSet<UUID>();
        for (var sent : relayed(speaker, TONE)) {
            assertNotEquals(speaker, sent.listener(), "nobody hears themselves");
            assertTrue(out.add(sent.listener()), "nobody hears anybody twice");
        }
        return out;
    }

    @Test
    void heldAndWaitingCallsHearNothingAndOnlyTheHolderBringsAudioBack() {
        another(3, CAROL);
        var bob = talking();
        var carol = engine.phones().dial(3, "ip:10.0.1.1", true);
        until(() -> state(3) == PhoneState.RINGING_OUT);
        assertTrue(service.pickUp(3, carol, CAROL, null));
        tick(2);
        assertEquals(Set.of(), heardBy(CAROL), "waiting");
        assertEquals(Set.of(BOB), heardBy(ALICE));

        assertTrue(engine.phones().hold(ALICE_PHONE, bob));
        assertEquals(Set.of(), heardBy(ALICE), "at once, before any tick");
        assertEquals(Set.of(), heardBy(BOB));
        tick(3);
        assertEquals(Set.of(), heardBy(BOB));
        assertFalse(engine.phones().resume(BOB_PHONE, bob), "the other side did not hold it");

        assertTrue(engine.phones().answer(ALICE_PHONE, carol));
        assertTrue(service.pickUp(ALICE_PHONE, carol, ALICE, null));
        until(() -> heardBy(CAROL).equals(Set.of(ALICE)));
        assertEquals(Set.of(CAROL), heardBy(ALICE));
        assertEquals(Set.of(), heardBy(BOB));
        assertTrue(engine.phones().swap(ALICE_PHONE));
        until(() -> heardBy(BOB).equals(Set.of(ALICE)));
        assertEquals(Set.of(), heardBy(CAROL));

        // Somebody else takes the phone: what Alice agreed to on the held call does not pass to them.
        pockets.remove(ALICE);
        extra.put(DAVE, ALICE_PHONE);
        voice.connections.put(DAVE, new FakeVoice.Connection());
        stand(DAVE, 7000);
        assertTrue(service.pickUp(ALICE_PHONE, bob, DAVE, null));
        assertTrue(engine.phones().swap(ALICE_PHONE));
        tick(5);
        assertEquals(Set.of(), heardBy(DAVE));
        assertEquals(Set.of(), heardBy(CAROL));
    }

    @Test
    void aConferenceOfFourAnnouncesNewcomersSurvivesABadPathAndEndsWithItsHost() {
        another(3, CAROL);
        another(4, DAVE);
        var bob = call(BOB_PHONE, BOB);
        var carol = call(3, CAROL);
        assertEquals(Set.of(), heardBy(BOB), "held");

        assertTrue(engine.phones().conference(ALICE_PHONE));
        tick(ANNOUNCE - 1);
        assertEquals(Set.of(), heardBy(BOB), "not before the newcomer was announced for a second");
        assertEquals(Set.of(), heardBy(CAROL));
        tick(15);
        assertEquals(Set.of(ALICE, CAROL), heardBy(BOB));
        assertEquals(Set.of(ALICE, BOB), heardBy(CAROL));
        assertEquals(Set.of(BOB, CAROL), heardBy(ALICE));
        assertEquals("ip:10.0.1.3",
                engine.phones().calls(BOB_PHONE).getFirst().members().getFirst().name(), "members are shown");

        var dave = engine.phones().invite(ALICE_PHONE, "ip:10.0.1.4");
        assertTrue(service.pickUp(ALICE_PHONE, dave, ALICE, null));
        until(() -> state(4) == PhoneState.RINGING_IN);
        assertTrue(engine.phones().answer(4, dave));
        assertTrue(service.pickUp(4, dave, DAVE, null));
        tick(ANNOUNCE);
        assertEquals(Set.of(), heardBy(DAVE), "still being announced");
        assertEquals(Set.of(ALICE, CAROL), heardBy(BOB), "the others keep talking");
        tick(15);
        assertEquals(Set.of(ALICE, BOB, CAROL), heardBy(DAVE));
        assertEquals(Set.of(ALICE, CAROL, DAVE), heardBy(BOB));

        // Dave's link breaks: only Dave goes quiet, at once.
        engine.remove(new NodePos("minecraft:overworld", 2, 0, -1));
        tick(1);
        assertEquals(Set.of(), heardBy(DAVE));
        assertEquals(Set.of(ALICE, CAROL), heardBy(BOB));
        assertEquals(Set.of(BOB, CAROL), heardBy(ALICE));

        assertTrue(engine.phones().removeMember(ALICE_PHONE, carol));
        tick(2);
        assertEquals(Set.of(), heardBy(CAROL));
        assertEquals(Set.of(ALICE), heardBy(BOB));

        engine.phones().hold(BOB_PHONE, bob);
        assertEquals(Set.of(), heardBy(BOB));
        tick(3);
        assertEquals(Set.of(), heardBy(ALICE));
        assertFalse(engine.phones().resume(ALICE_PHONE, bob), "only Bob holds it");
        engine.phones().resume(BOB_PHONE, bob);
        until(() -> heardBy(BOB).equals(Set.of(ALICE)));

        engine.phones().hangup(ALICE_PHONE);
        assertEquals(Set.of(), heardBy(ALICE));
        until(() -> state(BOB_PHONE) != PhoneState.ACTIVE);
        assertEquals(Set.of(), heardBy(BOB));
        assertTrue(engine.phones().calls(ALICE_PHONE).isEmpty());
    }

    private static final int ANNOUNCE = 20;
}
