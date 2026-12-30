package dev.trunkline.client.ui;

import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import java.util.function.Supplier;

/** A small live graph of two series (in and out), newest on the right, scaled to the larger one. */
public final class Graph extends BaseComponent {
    public static final int SAMPLES = 60;

    private final Supplier<long[][]> series;
    private final int accent;

    /** {@code series} gives {in, out}, each at most {@link #SAMPLES} values, oldest first. Read every frame. */
    public Graph(Supplier<long[][]> series, int accent) {
        this.series = series;
        this.accent = accent;
        sizing(Sizing.fill(100), Sizing.fixed(38));
    }

    private static String size(long bytes) {
        return bytes < 1000 ? bytes + " B" : String.format(java.util.Locale.ROOT, "%.1f kB", bytes / 1000.0);
    }

    @Override
    public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
        Theme.rounded(context, x, y, width, height, Theme.FIELD);
        context.drawManaged(() -> contents(context));
    }

    /** The words and the bars: one draw call for the words and one for the bars. */
    private void contents(OwoUIDrawContext context) {
        var data = series.get();
        long top = 64;
        for (var one : data) for (var v : one) top = Math.max(top, v);
        long peak = 0;
        for (var one : data) for (var v : one) peak = Math.max(peak, v);
        var font = net.minecraft.client.Minecraft.getInstance().font;
        context.drawString(font, Theme.t("graph.ago"), x + 3, y + 2, Theme.MUTED, false);
        var now = Theme.t("graph.now");
        context.drawString(font, now, x + width - 3 - font.width(now), y + 2, Theme.MUTED, false);
        var scale = peak == 0 ? Theme.t("graph.idle") : Theme.t("graph.peak", size(peak));
        context.drawString(font, scale, x + (width - font.width(scale)) / 2, y + 2, Theme.MUTED, false);
        int[] colours = { accent, Theme.GOOD };
        for (int s = 0; s < data.length; s++) {
            var values = data[s];
            for (int i = 0; i < values.length; i++) {
                int slot = SAMPLES - values.length + i;
                int left = x + 2 + slot * (width - 4) / SAMPLES;
                int right = x + 2 + (slot + 1) * (width - 4) / SAMPLES;
                int tall = (int) (values[i] * (height - 15) / top);
                if (values[i] > 0) tall = Math.max(1, tall);
                // In is a filled bar, out a line on top of it: two shapes, not only two colours.
                if (s == 0) context.fill(left, y + height - 2 - tall, right, y + height - 2, Theme.shade(colours[s], 0.7f));
                else if (tall > 0) context.fill(left, y + height - 3 - tall, right, y + height - 2 - tall, colours[s]);
            }
        }
        context.fill(x + 2, y + height - 2, x + width - 2, y + height - 1, Theme.BORDER);
    }
}
