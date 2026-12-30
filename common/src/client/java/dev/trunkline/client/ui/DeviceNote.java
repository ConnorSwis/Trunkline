package dev.trunkline.client.ui;

import dev.trunkline.mod.net.NotePackets;
import dev.trunkline.platform.ClientPayloadSink;
import dev.trunkline.platform.ClientPlatform;
import io.wispforest.owo.ui.container.FlowLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/**
 * The one banner of every device screen: the sentence behind a blue or red status light. A screen calls
 * {@link #tick} while it is open and shows {@link #text} (or {@link #banner}) at its top.
 */
public final class DeviceNote {
    private static NotePackets.Note last;
    private static Runnable changed = () -> {
    };
    private static int wait;
    /** The screen which is asking; its redraw is let go when another one, or none, is shown. */
    private static Screen asking;

    private DeviceNote() {
    }

    public static void payloads(ClientPayloadSink sink) {
        FactsPage.payloads(sink);
        sink.on(NotePackets.Note.TYPE, note -> {
            // A late answer for a screen which has gone is not kept.
            if (asking == null) return;
            if (note.equals(last)) return;
            last = note;
            changed.run();
        });
    }

    /** Asks about the device at {@code pos} once a second; {@code redraw} runs when the answer is a new one. */
    public static void tick(BlockPos pos, Runnable redraw) {
        changed = redraw;
        asking = Minecraft.getInstance().screen;
        if (last != null && !last.pos().equals(pos)) {
            last = null;
            wait = 0;
        }
        if (--wait > 0 || !ClientPlatform.get().canSend(NotePackets.Ask.TYPE)) return;
        wait = 20;
        ClientPlatform.get().send(new NotePackets.Ask(pos));
    }

    /** At the end of every client tick: lets go of a screen which is no longer shown. */
    public static void released(Minecraft client) {
        if (asking != null && client.screen != asking) clear();
    }

    /** Forgets the note and the screen; also when the connection ends. */
    public static void clear() {
        last = null;
        wait = 0;
        asking = null;
        changed = () -> {
        };
    }

    /** The sentence, or null when nothing is wrong with the device at {@code pos}. */
    public static Component text(BlockPos pos) {
        if (last == null || last.key().isEmpty() || !last.pos().equals(pos)) return null;
        var args = last.args().stream()
                .map(a -> a.startsWith("@") ? Component.translatable(a.substring(1)) : (Object) a).toArray();
        return Component.translatable(last.key(), args);
    }

    /** Red for a fault, blue for something still to set up, as the lights are. */
    public static int colour() {
        return last != null && last.fault() ? Theme.BAD : 0xFF6AAAFF;
    }

    /** The device's own name as the server last told it, or "". */
    public static String name(BlockPos pos) {
        return last == null || pos == null || !last.pos().equals(pos) ? "" : last.name();
    }

    /** Whether the server last said that the player may rename the device at {@code pos}. */
    public static boolean mayRename(BlockPos pos) {
        return last != null && last.pos().equals(pos) && last.rename();
    }

    public static void rename(BlockPos pos, String name) {
        if (ClientPlatform.get().canSend(NotePackets.Rename.TYPE)) {
            ClientPlatform.get().send(new NotePackets.Rename(pos, name.strip()));
        }
    }

    /** Adds the sentence to {@code into}, if there is one. */
    public static void banner(FlowLayout into, BlockPos pos) {
        var text = text(pos);
        if (text != null) into.child(Txt.wrapped(text, colour()));
    }
}
