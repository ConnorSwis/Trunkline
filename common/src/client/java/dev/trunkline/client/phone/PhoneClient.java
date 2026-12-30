package dev.trunkline.client.phone;

import com.mojang.blaze3d.platform.InputConstants;
import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Notices;
import dev.trunkline.client.ui.Theme;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhonePackets;
import dev.trunkline.platform.ClientPayloadSink;
import dev.trunkline.platform.ClientPlatform;
import java.util.List;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Opens and updates the phone screens, and shows the ringing banner with its two keys while they are closed. */
public final class PhoneClient {
    private static final KeyMapping ACCEPT = new KeyMapping("key.trunkline.phone.accept",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_Y, "key.categories.trunkline");
    private static final KeyMapping DECLINE = new KeyMapping("key.trunkline.phone.decline",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_U, "key.categories.trunkline");

    private static PhonePackets.Ring ringing;

    private PhoneClient() {
    }

    /** The call the banner is showing, or null. */
    public static PhonePackets.Ring ringing() {
        return ringing;
    }

    public static void payloads(ClientPayloadSink sink) {
        SetupPages.payloads(sink);
        PageViews.payloads(sink);
        sink.on(PhonePackets.State.TYPE, state -> {
            var client = Minecraft.getInstance();
            if (client.screen instanceof CellScreen screen && screen.view().phone().equals(state.view().phone())) {
                screen.update(state.view());
            } else if (state.open()) {
                client.setScreen(new CellScreen(state.view()));
            }
        });
        sink.on(PhonePackets.Desk.TYPE, desk -> {
            var client = Minecraft.getInstance();
            if (client.screen instanceof DeskPhoneScreen screen && screen.view().pos().equals(desk.view().pos())) {
                screen.update(desk.view());
            } else if (desk.open()) {
                client.setScreen(new DeskPhoneScreen(desk.view()));
            }
        });
        sink.on(PhonePackets.Result.TYPE, result -> {
            if (Minecraft.getInstance().screen instanceof PhoneShell screen) screen.answer(result);
            else if (!result.ok() && Minecraft.getInstance().player != null) {
                Minecraft.getInstance().player.displayClientMessage(PhoneShell.message(result.key()), true);
            }
        });
        sink.on(PhonePackets.Ring.TYPE, ring -> {
            if (ring.ringing()) ringing = ring;
            else if (ringing != null && ringing.callId().equals(ring.callId())) ringing = null;
        });
        sink.on(PhonePackets.Note.TYPE, note -> {
            if (Minecraft.getInstance().screen instanceof CellScreen screen && screen.view().phone().equals(note.phone())
                    && screen.reading(note.peer())) {
                return;
            }
            // Without a signature, a contact's name is not put on it: only the number it claims.
            var title = note.verified() ? PhoneShell.say("caller.verified", note.from())
                    : note.from().equals(note.peer()) ? PhoneShell.say("toast.unverified", note.from())
                    : PhoneShell.say("toast.claims", note.peer());
            Notices.push(note.phone(), "text", note.peer(), Icon.PENCIL, title, Component.literal(note.text()));
        });
        sink.on(PhonePackets.Told.TYPE, told -> {
            // The open phone already says who joined, on the call page.
            if (told.kind().equals("joined") && Minecraft.getInstance().screen instanceof CellScreen screen
                    && screen.view().phone().equals(told.phone())) {
                return;
            }
            // A web app's notice: who is "App: title", peer the app's id. The Apps page shows the list itself.
            boolean notice = told.kind().equals("notice");
            if (notice && Minecraft.getInstance().screen instanceof CellScreen screen
                    && screen.view().phone().equals(told.phone()) && screen.pageName().equals("apps")) {
                return;
            }
            Notices.push(told.phone(), told.kind(), told.peer(), notice ? Icon.GLOBE : Icon.PHONE,
                    PhoneShell.say("told." + told.kind()), notice || told.kind().equals("joined")
                            ? Component.literal(told.who()) : PhoneShell.say("told.tap_to_text", told.who()));
        });
        sink.on(PhonePackets.PasswordChanged.TYPE, changed ->
                Notices.push(changed.phone(), "network", changed.ssid(), Icon.WIFI,
                        PhoneShell.say("toast.password_changed"), Component.literal(changed.ssid())));
    }

    /** The banner's two keys, in the order the loader registers them. */
    public static List<KeyMapping> keys() {
        return List.of(ACCEPT, DECLINE);
    }

    /** The player left a server: no banner, card or kept screen carries over. */
    public static void left() {
        ringing = null;
        CellScreen.forget();
        Notices.clear();
    }

    /** A screen closed while leaving may have been kept after that; nothing carries into the next world. */
    public static void joined() {
        CellScreen.forget();
    }

    /** The banner's keys, looked at at the end of every client tick. */
    public static void tick(Minecraft client) {
        // Only a key pressed by the player at the keyboard answers: this is what opens the microphone.
        while (ACCEPT.consumeClick()) {
            if (ringing != null && client.screen == null) {
                // A question to connect is only answered on the open phone: this shows it.
                boolean offer = ringing.kind().equals("offer");
                ClientPlatform.get().send(new PhonePackets.Act(ringing.phone(), 0,
                        offer ? new PhoneAction.Show() : new PhoneAction.Answer(ringing.callId())));
                if (!offer && client.player != null) {
                    client.player.displayClientMessage(PhoneShell.say("banner.answered"), true);
                }
                ringing = null;
            }
        }
        while (DECLINE.consumeClick()) {
            if (ringing != null && client.screen == null) {
                if (!ringing.kind().equals("offer")) {
                    ClientPlatform.get().send(new PhonePackets.Act(ringing.phone(), 0,
                            new PhoneAction.Decline(ringing.callId())));
                }
                ringing = null;
            }
        }
    }

    /** Cards and the call banner over the game, while no screen is open. */
    public static void banner(GuiGraphics g) {
        var client = Minecraft.getInstance();
        if (client.screen != null || client.options.hideGui) return;
        // Toasts go under the call banner, never over it.
        int below = ringing == null ? 6 : 58;
        int across = Math.min(200, g.guiWidth() - 12);
        for (var notice : Notices.current()) {
            below += Notices.draw(g, notice, g.guiWidth() - across - 6, below, across) + 4;
        }
        var font = client.font;
        if (ringing == null) {
            return;
        }
        boolean offer = ringing.kind().equals("offer");
        boolean waiting = ringing.kind().equals("waiting");
        var accept = PhoneShell.say(offer ? "banner.open" : waiting ? "banner.hold_answer" : "banner.accept",
                ACCEPT.getTranslatedKeyMessage());
        var decline = PhoneShell.say(offer ? "banner.later" : "banner.decline",
                DECLINE.getTranslatedKeyMessage());
        var caller = Component.literal(ringing.caller());
        var heading = PhoneShell.say(offer ? "banner.offer" : waiting ? "call.waiting" : "call.incoming");
        int w = Math.max(156, font.width(accept) + font.width(decline) + 34);
        w = Math.max(w, Math.min(260, font.width(caller) + 40));
        int x = g.guiWidth() - w - 6, y = 6;
        // The frame breathes while the call rings, so that it is seen at the edge of the eye.
        float beat = (float) (0.5 + 0.5 * Math.sin(System.currentTimeMillis() / 220.0));
        int glow = Math.round(80 + 140 * beat) << 24 | PhoneShell.GREEN & 0xFFFFFF;
        Theme.rounded(g, x - 2, y - 2, w + 4, 50, glow);
        Theme.framed(g, x, y, w, 46, 0xF8151920, PhoneShell.GREEN);
        g.drawManaged(() -> Look.disc(g, x + 15, y + 15, 9, PhoneShell.GREEN));
        PixelIcons.HANDSET.draw(g, x + 9, y + 9, 0xFFFFFFFF);
        g.drawString(font, heading, x + 29, y + 6, Theme.MUTED, false);
        g.drawString(font, font.plainSubstrByWidth(ringing.caller(), w - 34), x + 29, y + 17, Theme.TEXT, false);
        // The two keys as keys: one to take it, one to refuse it.
        // Each as wide as its words, sharing what is left over.
        int half = font.width(accept) + 8 + (w - 30 - font.width(accept) - font.width(decline)) / 2;
        Theme.rounded(g, x + 5, y + 29, half, 13, 0xFF1C4A33);
        Theme.rounded(g, x + 9 + half, y + 29, w - 14 - half, 13, 0xFF55262C);
        g.drawString(font, accept, x + 5 + Math.max(2, (half - font.width(accept)) / 2), y + 32, Theme.TEXT, false);
        g.drawString(font, decline, x + 9 + half + Math.max(2, (w - 14 - half - font.width(decline)) / 2), y + 32,
                Theme.TEXT, false);
    }
}
