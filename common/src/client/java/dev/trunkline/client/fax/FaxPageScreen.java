package dev.trunkline.client.fax;

import dev.trunkline.mod.fax.FaxPage;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** A printed fax page as a sheet of paper: who sent it, whether that is proved, when, and the text. */
public final class FaxPageScreen extends Screen {
    private static final int INK = 0xFF1E2126;
    private static final int FAINT = 0xFF6C6A62;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final FaxPage page;
    private final List<FormattedCharSequence> lines = new ArrayList<>();
    private int scroll;
    private int left;
    private int top;
    private int wide;
    private int tall;

    public FaxPageScreen(FaxPage page) {
        super(Component.translatable("item.trunkline.fax_page"));
        this.page = page;
    }

    static String time(long at) {
        return TIME.format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()));
    }

    @Override
    protected void init() {
        wide = Math.min(210, width - 16);
        tall = Math.min(230, height - 12);
        left = (width - wide) / 2;
        top = (height - tall) / 2;
        lines.clear();
        // Literal text only: a fax cannot bring formatting, links or translations with it.
        for (var line : page.text().split("\n", -1)) {
            if (line.isEmpty()) lines.add(FormattedCharSequence.EMPTY);
            else lines.addAll(font.split(Component.literal(line), wide - 20));
        }
    }

    private int visible() {
        return Math.max(1, (tall - 62) / 10);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        scroll = Math.clamp(scroll - (int) Math.signum(vertical) * 3, 0, Math.max(0, lines.size() - visible()));
        return true;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        renderTransparentBackground(g);
        g.fill(left + 3, top + 3, left + wide + 3, top + tall + 3, 0x60000000);
        g.fill(left, top, left + wide, top + tall, 0xFFF3EFE2);
        int x = left + 10;
        g.drawString(font, clip(Component.translatable("item.trunkline.fax_page.from",
                Component.literal(page.from())).getString()), x, top + 8, INK, false);
        g.drawString(font, clip(Component.translatable(page.verified() ? "gui.trunkline.fax.verified"
                : "gui.trunkline.fax.unverified").getString() + " - " + time(page.at())), x, top + 19, FAINT, false);
        g.drawString(font, clip(page.title()), x, top + 30, INK, false);
        g.fill(x, top + 41, left + wide - 10, top + 42, FAINT);
        for (int i = 0; i < visible() && scroll + i < lines.size(); i++) {
            g.drawString(font, lines.get(scroll + i), x, top + 46 + i * 10, INK, false);
        }
        var foot = Component.translatable("item.trunkline.fax_page.page", page.page(), page.pages()).getString()
                + (lines.size() > visible() ? "  \u2195" : "");
        g.drawString(font, foot, left + wide - 10 - font.width(foot), top + tall - 12, FAINT, false);
    }

    private String clip(String text) {
        return font.width(text) <= wide - 20 ? text
                : font.plainSubstrByWidth(text, wide - 20 - font.width("...")) + "...";
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
