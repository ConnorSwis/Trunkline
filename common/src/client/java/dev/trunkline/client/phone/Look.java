package dev.trunkline.client.phone;

import dev.trunkline.client.ui.Theme;
import io.wispforest.owo.ui.base.BaseComponent;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.Sizing;
import net.minecraft.client.gui.GuiGraphics;

/**
 * What makes the phone look like one device: its wallpapers, the tiles of its apps, round pictures of people and
 * the rings of a call. Everything is plain fills, drawn in one batch.
 */
final class Look {
    /** Top and bottom colour of each wallpaper; {@link #wallpaper} adds its drawing. */
    static final int[][] WALLPAPERS = { { 0xFF1B2A4A, 0xFF0B1020 }, { 0xFF3B2355, 0xFF140C24 },
            { 0xFF12463F, 0xFF081C1A }, { 0xFF5A2E3A, 0xFF1E0F16 }, { 0xFF5C451B, 0xFF201708 },
            { 0xFF1F5673, 0xFF0A2233 }, { 0xFF3A3F4B, 0xFF14161B }, { 0xFF000000, 0xFF000000 } };

    private Look() {
    }

    /** A number between 0 and {@code below}, the same every time for the same {@code of}. */
    private static int spread(int of, int below) {
        int mixed = (of + 1) * 0x9E3779B1;
        return Math.floorMod(mixed ^ mixed >>> 15, Math.max(1, below));
    }

    static void wallpaper(GuiGraphics g, int index, int x, int y, int w, int h) {
        int chosen = Math.floorMod(index, WALLPAPERS.length);
        g.fillGradient(x, y, x + w, y + h, WALLPAPERS[chosen][0], WALLPAPERS[chosen][1]);
        g.drawManaged(() -> drawing(g, chosen, x, y, w, h));
    }

    private static void drawing(GuiGraphics g, int index, int x, int y, int w, int h) {
        switch (index) {
            // Midnight: stars, and a thin moon.
            case 0 -> {
                for (int i = 0; i < 34; i++) {
                    int sx = x + spread(i, w - 2), sy = y + spread(i + 97, h * 3 / 4);
                    g.fill(sx, sy, sx + 1, sy + 1, i % 5 == 0 ? 0x90FFFFFF : 0x48FFFFFF);
                }
                // Faint: pages have their words here.
                crescent(g, x + w - 22, y + h / 6, 9, 0x1CFFF3C4);
            }
            // Dusk: a low sun cut by bands.
            case 1 -> {
                int cy = y + h * 3 / 4;
                for (int i = 0; i < 4; i++) disc(g, x + w / 2, cy, 44 - i * 9, 0x14FF9A62);
                for (int i = 0; i < 6; i++) {
                    g.fill(x, cy + i * (i + 3), x + w, cy + i * (i + 3) + 1 + i / 2, 0x30140C24);
                }
            }
            // Forest: two ridges of pines.
            case 2 -> {
                pines(g, x, y + h - 30, w, h, 13, 0x30000000);
                pines(g, x + 7, y + h - 12, w - 7, h, 17, 0x50000000);
            }
            // Rose: petals.
            case 3 -> {
                for (int i = 0; i < 16; i++) {
                    int px = x + 3 + spread(i, w - 9), py = y + 3 + spread(i + 41, h - 9);
                    g.fill(px + 1, py, px + 3, py + 4, 0x20FFB3C1);
                    g.fill(px, py + 1, px + 4, py + 3, 0x20FFB3C1);
                }
            }
            // Amber: stepped hills.
            case 4 -> {
                hill(g, x, y + h - 58, w, h + y, w / 4, 30, 0x18FFD27F);
                hill(g, x, y + h - 40, w, h + y, w * 3 / 4, 34, 0x20FFC15C);
                hill(g, x, y + h - 20, w, h + y, w / 2, 16, 0x30000000);
            }
            // Ocean: rows of small waves.
            case 5 -> {
                for (int row = 0; row < 7; row++) {
                    int py = y + h / 2 + row * row + row * 7;
                    if (py >= y + h - 3) break;
                    for (int px = x + row * 5 % 16; px + 8 < x + w; px += 16) {
                        g.fill(px + 2, py, px + 6, py + 1, 0x2CBFE8FF);
                        g.fill(px, py + 1, px + 2, py + 2, 0x20BFE8FF);
                        g.fill(px + 6, py + 1, px + 8, py + 2, 0x20BFE8FF);
                    }
                }
            }
            // Slate: a fine grid with a few lit nodes.
            case 6 -> {
                for (int px = x + 10; px < x + w; px += 20) g.fill(px, y, px + 1, y + h, 0x10FFFFFF);
                for (int py = y + 10; py < y + h; py += 20) g.fill(x, py, x + w, py + 1, 0x10FFFFFF);
                for (int i = 0; i < 9; i++) {
                    int px = x + 9 + 20 * spread(i, Math.max(1, (w - 11) / 20 + 1));
                    int py = y + 9 + 20 * spread(i + 23, Math.max(1, (h - 11) / 20 + 1));
                    if (px + 3 <= x + w && py + 3 <= y + h) g.fill(px, py, px + 3, py + 3, 0x5035B8C9);
                }
            }
            default -> {
            }
        }
    }

    private static void pines(GuiGraphics g, int x, int base, int w, int screen, int apart, int colour) {
        for (int left = x, i = 0; left + 11 <= x + w; left += apart, i++) {
            int tall = 14 + spread(i + apart, 10);
            for (int row = 0; row < tall; row++) {
                int half = 1 + (row % 7 + row / 3) * 5 / 11;
                half = Math.min(5, half);
                g.fill(left + 5 - half, base - tall + row, left + 6 + half, base - tall + row + 1, colour);
            }
            g.fill(left + 4, base, left + 7, base + 8, colour);
        }
    }

    /** A rounded hill in steps of three pixels, filled down to {@code floor}. */
    private static void hill(GuiGraphics g, int x, int crest, int w, int floor, int peak, int rise, int colour) {
        for (int px = 0; px < w; px += 3) {
            float away = (px - peak) / (float) Math.max(1, w / 2);
            int top = crest + Math.round(rise * Math.min(1f, away * away));
            if (top < floor) g.fill(x + px, top, x + Math.min(w, px + 3), floor, colour);
        }
    }

    /** A disc with another, a little up and to the right, taken out of it. */
    private static void crescent(GuiGraphics g, int cx, int cy, int radius, int colour) {
        for (int dy = -radius; dy <= radius; dy++) {
            int half = (int) Math.round(Math.sqrt((radius + 0.5) * (radius + 0.5) - dy * dy)) - 1;
            int up = dy + 3;
            double within = (double) radius * radius - up * up;
            int end = within < 0 ? half : Math.min(half, 4 - (int) Math.round(Math.sqrt(within)));
            if (half >= 0 && end >= -half) g.fill(cx - half, cy + dy, cx + end + 1, cy + dy + 1, colour);
        }
    }

    static void disc(GuiGraphics g, int cx, int cy, int radius, int colour) {
        for (int dy = -radius; dy <= radius; dy++) {
            int half = (int) Math.round(Math.sqrt((radius + 0.5) * (radius + 0.5) - dy * dy)) - 1;
            if (half >= 0) g.fill(cx - half, cy + dy, cx + half + 1, cy + dy + 1, colour);
        }
    }

    private static void ring(GuiGraphics g, int cx, int cy, int radius, int colour) {
        for (int dy = -radius; dy <= radius; dy++) {
            int outer = (int) Math.round(Math.sqrt((radius + 0.5) * (radius + 0.5) - dy * dy)) - 1;
            double within = (radius - 0.5) * (radius - 0.5) - dy * dy;
            int inner = within <= 0 ? 0 : (int) Math.round(Math.sqrt(within)) - 1;
            if (outer < 0) continue;
            if (inner <= 0) {
                g.fill(cx - outer, cy + dy, cx + outer + 1, cy + dy + 1, colour);
            } else {
                g.fill(cx - outer, cy + dy, cx - inner, cy + dy + 1, colour);
                g.fill(cx + inner + 1, cy + dy, cx + outer + 1, cy + dy + 1, colour);
            }
        }
    }

    /** The tile behind an app's drawing: lit from above, with a shadow under it. */
    static void tile(GuiGraphics g, int x, int y, int size, int colour, boolean hovered) {
        int face = hovered ? colour : Theme.shade(colour, 0.86f);
        Theme.rounded(g, x, y + 2, size, size, 0x50000000);
        Theme.rounded(g, x, y, size, size, Theme.shade(face, 0.72f));
        Theme.rounded(g, x, y, size, size - 2, face);
        g.fill(x + 2, y + 1, x + size - 2, y + 2, 0x50FFFFFF);
        g.fill(x + 1, y + 2, x + size - 1, y + size / 2 - 2, 0x14FFFFFF);
    }

    /** A colour of one's own for a name, the same everywhere on the phone. */
    static int colour(String name) {
        int[] colours = { 0xFF4C78A8, 0xFF7C6BB0, 0xFF3F8F6F, 0xFFA86B4C, 0xFFA8546B, 0xFF4C8FA8 };
        return colours[Math.floorMod(name.hashCode(), colours.length)];
    }

    /**
     * The picture of the other side of a call: a disc with their initial, or a figure for a number, with rings
     * going out while the call rings.
     */
    static final class Caller extends BaseComponent {
        private static final int SIZE = 46;
        private static final int RADIUS = 14;
        private final String name;
        private final int ringColour;

        /** {@code ringColour} 0: no rings. */
        Caller(String name, int ringColour) {
            this.name = name;
            this.ringColour = ringColour;
            sizing(Sizing.fill(100), Sizing.fixed(SIZE));
        }

        @Override
        public void draw(OwoUIDrawContext context, int mouseX, int mouseY, float partialTicks, float delta) {
            int cx = x + width / 2, cy = y + SIZE / 2;
            context.drawManaged(() -> {
                if (ringColour != 0) {
                    for (int i = 0; i < 2; i++) {
                        float out = (System.currentTimeMillis() % 1400 / 1400f + i / 2f) % 1f;
                        int alpha = Math.round(110 * (1 - out));
                        ring(context, cx, cy, RADIUS + 2 + Math.round(out * 7), alpha << 24 | ringColour & 0xFFFFFF);
                    }
                }
                disc(context, cx, cy, RADIUS, name.isEmpty() ? 0xFF44506A : colour(name));
            });
            if (name.isEmpty()) {
                PixelIcons.PERSON.draw(context, cx - 6, cy - 6, 0xFFFFFFFF);
                return;
            }
            var initial = name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(java.util.Locale.ROOT);
            var font = Parts.font();
            var pose = context.pose();
            pose.pushPose();
            pose.translate(cx - font.width(initial) + 1, cy - 7, 0);
            pose.scale(2, 2, 1);
            context.drawString(font, initial, 0, 0, 0xFFFFFFFF, false);
            pose.popPose();
        }
    }
}
