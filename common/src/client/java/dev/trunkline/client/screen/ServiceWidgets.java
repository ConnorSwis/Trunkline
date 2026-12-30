package dev.trunkline.client.screen;

import dev.trunkline.client.ui.Icon;
import dev.trunkline.client.ui.Theme;
import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;

/** Small drawings of the registry, rack and analyzer screens. */
final class ServiceWidgets {
    private ServiceWidgets() {
    }

    /** The line between two links of a path; broken it is dashed and cut by a cross. */
    static final class Link extends BaseComponent {
        private final int colour;
        private final boolean cut;

        Link(int colour, boolean cut) {
            this.colour = colour;
            this.cut = cut;
            sizing(Sizing.fill(100), Sizing.fixed(9));
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            // Under the icon of the card, which starts 6 pixels in and is 18 wide.
            int middle = x + 14;
            if (!cut) {
                context.fill(middle, y, middle + 2, y + height, colour);
                return;
            }
            context.fill(middle, y, middle + 2, y + 2, colour);
            context.fill(middle, y + height - 2, middle + 2, y + height, colour);
            for (int i = 0; i < 5; i++) {
                context.fill(middle - 1 + i, y + 2 + i, middle + i, y + 3 + i, colour);
                context.fill(middle + 3 - i, y + 2 + i, middle + 4 - i, y + 3 + i, colour);
            }
        }
    }

    /** How much of a limit is used, as a bar; the numbers are written beside it. */
    static final class Meter extends BaseComponent {
        private final int used;
        private final int limit;
        private final int colour;

        Meter(int used, int limit, int colour) {
            this.used = used;
            this.limit = limit;
            this.colour = colour;
            sizing(Sizing.fill(100), Sizing.fixed(7));
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            Theme.framed(context, x, y, width, height, Theme.FIELD, Theme.BORDER);
            int full = limit <= 0 ? (used > 0 ? width - 2 : 0)
                    : (int) Math.min(width - 2, (long) (width - 2) * used / limit);
            if (full > 0) context.fill(x + 1, y + 1, x + 1 + full, y + height - 1, colour);
        }
    }

    /** Signal strength as four bars. */
    static final class Signal extends BaseComponent {
        private final int bars;

        Signal(int bars) {
            this.bars = bars;
            sizing(Sizing.fixed(Icon.SIZE + 2), Sizing.fixed(Icon.SIZE));
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            for (int i = 0; i < 4; i++) {
                context.fill(x + i * 3, y + height - 3 * (i + 1), x + i * 3 + 2, y + height,
                        i < bars ? Theme.GOOD : Theme.BORDER);
            }
        }
    }
}
