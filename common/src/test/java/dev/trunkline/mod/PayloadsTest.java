package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.trunkline.mod.device.DevicePackets;
import dev.trunkline.mod.fax.FaxAction;
import dev.trunkline.mod.fax.FaxPackets;
import dev.trunkline.mod.gui.LockedPackets;
import dev.trunkline.mod.gui.screen.FactsPackets;
import dev.trunkline.mod.gui.phone.PhonePackets;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.ScreenPackets;
import dev.trunkline.mod.gui.services.ServiceAction;
import dev.trunkline.mod.gui.services.ServicePackets;
import dev.trunkline.mod.net.NotePackets;
import dev.trunkline.platform.PayloadSink;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.Test;

/** The payloads both loaders register, and their bytes: a change here breaks clients of the same version. */
class PayloadsTest {
    /** Collects what is declared, instead of a loader. */
    private static final class Recorded implements PayloadSink {
        final List<String> declared = new ArrayList<>();
        final Map<CustomPacketPayload.Type<?>, StreamCodec<? super RegistryFriendlyByteBuf, ?>> codecs = new HashMap<>();

        @Override
        public <T extends CustomPacketPayload> void toClient(CustomPacketPayload.Type<T> type,
                StreamCodec<? super RegistryFriendlyByteBuf, T> codec) {
            declared.add("client " + type.id());
            codecs.put(type, codec);
        }

        @Override
        public <T extends CustomPacketPayload> void toServer(CustomPacketPayload.Type<T> type,
                StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, ServerPlayer> handler) {
            declared.add("server " + type.id());
            codecs.put(type, codec);
        }
    }

    private static Recorded declare() {
        var recorded = new Recorded();
        Payloads.register(recorded);
        return recorded;
    }

    @Test
    void everyPayloadIsDeclaredOnceWithItsDirection() {
        var expected = new ArrayList<String>();
        for (var id : "screen_state screen_answer note service_state service_answer facts locked control cable_refused".split(" ")) {
            expected.add("client trunkline:" + id);
        }
        for (var id : ("phone_state phone_desk phone_result phone_ring phone_told phone_note "
                + "phone_password_changed phone_setup "
                + "fax_state fax_answer phone_page locker_view").split(" ")) {
            expected.add("client trunkline:" + id);
        }
        for (var id : ("screen_act note_ask service_act phone_act phone_desk_act "
                + "phone_setup_act fax_act phone_page_act locker_action device_reset facts_ask unlock rename set_keep").split(" ")) {
            expected.add("server trunkline:" + id);
        }
        var declared = declare().declared;
        assertEquals(expected.stream().sorted().toList(), declared.stream().sorted().toList());
    }

    @Test
    void theBytesOfThePayloadsStayAsTheyAre() {
        var codecs = declare().codecs;
        var at = new BlockPos(1, 2, 3);
        var pos = "0000004000003002";
        fixture(codecs, new NotePackets.Ask(at), pos);
        fixture(codecs, new NotePackets.Note(at, true, "k", List.of("a"), "n", true), pos + "01016b010161016e01");
        fixture(codecs, new NotePackets.Rename(at, "n"), pos + "016e");
        fixture(codecs, new ScreenPackets.Answer(true, false, "a.b", "d"), "010003612e620164");
        fixture(codecs, new ScreenPackets.Act(at, 7, new ScreenAction.Close()), pos + "0700");
        fixture(codecs, new ServicePackets.Act(at, 1, new ServiceAction.Search("x")), pos + "01010178");
        fixture(codecs, new FaxPackets.Answer(true, "ok"), "01026f6b");
        fixture(codecs, new DevicePackets.Reset(at), pos);
        fixture(codecs, new dev.trunkline.mod.net.CablePackets.Refused(at), pos);
        fixture(codecs, new dev.trunkline.mod.gui.ControlPackets.SetKeep(at, true), pos + "01");
        fixture(codecs, new dev.trunkline.mod.gui.ControlPackets.Control(at, true, false, true, false, true, "n"),
                pos + "0100010001016e");
        fixture(codecs, new FactsPackets.Ask(at), pos);
        fixture(codecs, new LockedPackets.Locked(at, "b", 3, "", "k"), pos + "01620300016b");
        fixture(codecs, new LockedPackets.Unlock(at, "pw", false), pos + "02707700");
        fixture(codecs, new FaxPackets.Act(new FaxAction.Read(5)), "0305");
        fixture(codecs, new PhonePackets.Result(300, true, false, "k"), "ac020100016b");
        fixture(codecs, new PhonePackets.Ring("p", "c", "n", true, "call"), "01700163016e010463616c6c");
        fixture(codecs, new PhonePackets.PasswordChanged("p", "s"), "01700173");
    }

    @Test
    void anOversizedActionIsRefused() {
        var codecs = declare().codecs;
        var buffer = buffer();
        buffer.writeZero(2049);
        assertThrows(DecoderException.class, () -> codecs.get(FaxPackets.Act.TYPE).decode(buffer));
    }

    /** The password a locked screen sends is bounded, so that a client cannot have the server hash a long one. */
    @Test
    void anOversizedPasswordIsRefused() {
        var codecs = declare().codecs;
        var buffer = buffer();
        buffer.writeBlockPos(new BlockPos(1, 2, 3));
        buffer.writeUtf("x".repeat(LockedPackets.MAX_PASSWORD + 1));
        buffer.writeBoolean(false);
        assertThrows(DecoderException.class, () -> codecs.get(LockedPackets.Unlock.TYPE).decode(buffer));
    }

    /** Whatever a modified client sends is refused as bad bytes, and never makes the server reserve much memory. */
    @Test
    void garbageFromAClientIsOnlyEverRefused() {
        var recorded = declare();
        var random = new java.util.Random(7);
        for (var entry : recorded.codecs.entrySet()) {
            var id = entry.getKey().id().toString();
            if (!recorded.declared.contains("server " + id)) continue;
            for (int round = 0; round < 3000; round++) {
                var bytes = new byte[random.nextInt(64)];
                random.nextBytes(bytes);
                // Small counts and lengths get further into the codec than raw noise does.
                if (round % 2 == 0) for (int i = 0; i < bytes.length; i++) bytes[i] &= 7;
                var buffer = buffer();
                buffer.writeBytes(bytes);
                try {
                    entry.getValue().decode(buffer);
                } catch (RuntimeException refused) {
                    // What the connection drops the sender for. An Error (memory, stack) would fail the test.
                }
            }
        }
    }

    private static RegistryFriendlyByteBuf buffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
    }

    @SuppressWarnings("unchecked")
    private static <T extends CustomPacketPayload> void fixture(
            Map<CustomPacketPayload.Type<?>, StreamCodec<? super RegistryFriendlyByteBuf, ?>> codecs, T payload,
            String hex) {
        var codec = (StreamCodec<? super RegistryFriendlyByteBuf, T>) codecs.get(payload.type());
        var written = buffer();
        codec.encode(written, payload);
        var bytes = new byte[written.readableBytes()];
        written.getBytes(written.readerIndex(), bytes);
        assertArrayEquals(HexFormat.of().parseHex(hex), bytes, payload.type().id().toString());
        assertEquals(payload, codec.decode(written));
        assertEquals(0, written.readableBytes());
    }
}
