package dev.trunkline.client.ui;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;

/**
 * Short-lived cards in the style of the incoming call banner: an icon, a title in bold and up to two lines. This
 * keeps what is waiting to be seen; whoever draws them chooses where, and what a click on one does.
 */
public final class Notices {
    private static final long LASTS = 5000;
    private static final long SLIDE = 200;
    private static final int MOST = 3;

    /** {@code owner}, {@code kind} and {@code target} say what it is about; a newer one of the same replaces it. */
    public record Notice(String owner, String kind, String target, Icon icon, Component title, Component body,
            long shownAt, long until) {
        private boolean about(String owner, String kind, String target) {
            return this.owner.equals(owner) && this.kind.equals(kind) && this.target.equals(target);
        }
    }

    private static final List<Notice> WAITING = new ArrayList<>();

    private Notices() {
    }

    public static void push(String owner, String kind, String target, Icon icon, Component title, Component body) {
        long now = System.currentTimeMillis();
        long shownAt = now;
        for (var old : current()) {
            if (old.about(owner, kind, target)) shownAt = old.shownAt();
        }
        dismiss(owner, kind, target);
        WAITING.add(new Notice(owner, kind, target, icon, title, body, shownAt, now + LASTS));
        while (WAITING.size() > MOST) WAITING.removeFirst();
    }

    /** The newest first. */
    public static List<Notice> current() {
        long now = System.currentTimeMillis();
        WAITING.removeIf(n -> n.until() <= now);
        return List.copyOf(WAITING).reversed();
    }

    /** Removes every card of one kind, whatever it is about. */
    public static void dismiss(String owner, String kind) {
        WAITING.removeIf(n -> n.owner().equals(owner) && n.kind().equals(kind));
    }

    public static void dismiss(String owner, String kind, String target) {
        WAITING.removeIf(n -> n.about(owner, kind, target));
    }

    public static void clear() {
        WAITING.clear();
    }

    /** Draws one card, sliding down into place, and returns its height. */
    public static int draw(GuiGraphics g, Notice notice, int x, int y, int width) {
        return draw(g, notice, x, y, width, 2);
    }

    /** As above, with at most {@code most} lines under the title. */
    public static int draw(GuiGraphics g, Notice notice, int x, int y, int width, int most) {
        var font = Minecraft.getInstance().font;
        int room = width - 30;
        var lines = font.getSplitter().splitLines(notice.body(), room, net.minecraft.network.chat.Style.EMPTY);
        int count = Math.max(1, Math.min(most, lines.size()));
        int height = 20 + 10 * count;
        float in = Math.min(1f, (System.currentTimeMillis() - notice.shownAt()) / (float) SLIDE);
        int top = y - Math.round((1 - in) * height);
        Theme.framed(g, x, top, width, height, 0xF0151920, Theme.GOOD);
        notice.icon().draw(g, x + 7, top + 6, 0xFFFFFFFF);
        g.drawString(font, cut((Component) notice.title().copy().withStyle(ChatFormatting.BOLD), room, false), x + 24, top + 6,
                Theme.TEXT, false);
        for (int i = 0; i < count && i < lines.size(); i++) {
            var line = i == count - 1 && lines.size() > count ? cut(lines.get(i), room, true) : lines.get(i);
            g.drawString(font, net.minecraft.locale.Language.getInstance().getVisualOrder(line), x + 24,
                    top + 17 + i * 10, Theme.MUTED, false);
        }
        return height;
    }

    private static net.minecraft.util.FormattedCharSequence cut(Component text, int room, boolean always) {
        return net.minecraft.locale.Language.getInstance().getVisualOrder(cut((FormattedText) text, room, always));
    }

    private static FormattedText cut(FormattedText text, int room, boolean always) {
        var font = Minecraft.getInstance().font;
        if (!always && font.width(text) <= room) return text;
        return FormattedText.composite(font.substrByWidth(text, room - font.width("...")), FormattedText.of("..."));
    }
}
