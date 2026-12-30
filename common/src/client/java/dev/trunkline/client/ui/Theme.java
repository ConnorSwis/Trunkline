package dev.trunkline.client.ui;

import io.wispforest.owo.ui.core.Surface;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

/**
 * The one look of every screen: rounded dark panels, one accent per device type, an 8 pixel grid (4 in tight
 * places). Text colours are chosen for contrast on the panel and card colours.
 */
public final class Theme {
    public static final int WINDOW = 0xF4151920;
    public static final int HEADER = 0xFF1D2330;
    public static final int SIDEBAR = 0xFF10141B;
    public static final int CARD = 0xFF222A38;
    public static final int CARD_HOVER = 0xFF2B3546;
    public static final int FIELD = 0xFF0D1016;
    public static final int BORDER = 0xFF3A465C;
    public static final int TEXT = 0xFFEDF1F8;
    public static final int MUTED = 0xFF9DA9BD;
    public static final int GOOD = 0xFF52CC93;
    public static final int WARN = 0xFFF2B637;
    public static final int BAD = 0xFFEF6B77;
    public static final int OFF = 0xFF8D98AB;

    /** The default accent of each kind of device, the same as the trim of its block. */
    public static final int ROUTER = 0xFF35B8C9;
    public static final int SWITCH = 0xFF3F78D8;
    public static final int ACCESS_POINT = 0xFF7FA6D8;
    public static final int NIC = 0xFF9AA3AD;
    public static final int RACK = 0xFF7D93AC;
    public static final int REGISTRY = 0xFF9A5BC8;
    public static final int BACKBONE = 0xFF1FA59A;
    public static final int TOWER = 0xFFC8452F;
    public static final int PHONE = 0xFFB8433A;
    public static final int FAX = 0xFFB79B62;
    public static final int LOCKER = 0xFF6D8FB3;
    public static final int TAP = 0xFFE0B83A;
    public static final int RELAY = 0xFFD04848;

    /** The colours of the status light, which mean the same on every device and are used for nothing else. */
    public static final int LIGHT_OFF = 0xFF59606E;
    public static final int LIGHT_SETUP = 0xFF4C8DF5;
    public static final int LIGHT_IDLE = 0xFF3FD46F;
    public static final int LIGHT_BUSY = 0xFFF5A623;
    public static final int LIGHT_FAULT = 0xFFF0434E;

    public static final int GAP = 4;
    public static final int PAD = 8;
    /** Between the fields of a dialog, so that each label reads with the control under it. */
    public static final int FIELD_GAP = 7;

    private Theme() {
    }

    public static Component t(String key, Object... args) {
        return Component.translatable("gui.trunkline." + key, args);
    }

    /**
     * A filled rectangle with softened corners, sent to the graphics card in one go: outside
     * {@link GuiGraphics#drawManaged} every fill is a draw call of its own.
     */
    public static void rounded(GuiGraphics g, int x, int y, int w, int h, int colour) {
        g.drawManaged(() -> corners(g, x, y, w, h, colour));
    }

    private static void corners(GuiGraphics g, int x, int y, int w, int h, int colour) {
        if (w < 6 || h < 6) {
            g.fill(x, y, x + w, y + h, colour);
            return;
        }
        g.fill(x + 2, y, x + w - 2, y + 1, colour);
        g.fill(x + 1, y + 1, x + w - 1, y + 2, colour);
        g.fill(x, y + 2, x + w, y + h - 2, colour);
        g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, colour);
        g.fill(x + 2, y + h - 1, x + w - 2, y + h, colour);
    }

    /** A rounded rectangle with a one pixel border. */
    public static void framed(GuiGraphics g, int x, int y, int w, int h, int fill, int border) {
        // Not through rounded: a managed draw inside another would end it early.
        g.drawManaged(() -> {
            corners(g, x, y, w, h, border);
            corners(g, x + 1, y + 1, w - 2, h - 2, fill);
        });
    }

    /** A raised panel: lighter along the top edge, darker along the bottom. */
    public static void raised(GuiGraphics g, int x, int y, int w, int h, int fill) {
        g.drawManaged(() -> {
            corners(g, x, y, w, h, fill);
            if (w > 6 && h > 6) {
                g.fill(x + 2, y, x + w - 2, y + 1, mix(fill, 0xFFFFFFFF, 0.13f));
                g.fill(x + 2, y + h - 1, x + w - 2, y + h, mix(fill, 0xFF000000, 0.45f));
            }
        });
    }

    /** A sunken well, for what is shown on a device: darker along the top edge. */
    public static void sunken(GuiGraphics g, int x, int y, int w, int h) {
        g.drawManaged(() -> {
            corners(g, x, y, w, h, FIELD);
            if (w > 6 && h > 6) {
                g.fill(x + 2, y, x + w - 2, y + 1, 0xFF05070A);
                g.fill(x + 2, y + h - 1, x + w - 2, y + h, 0xFF2A3345);
            }
        });
    }

    /** {@code a} moved towards {@code b} by {@code part} of the way; the alpha of {@code a} stays. */
    public static int mix(int a, int b, float part) {
        int r = Math.round((a >> 16 & 255) * (1 - part) + (b >> 16 & 255) * part);
        int gr = Math.round((a >> 8 & 255) * (1 - part) + (b >> 8 & 255) * part);
        int bl = Math.round((a & 255) * (1 - part) + (b & 255) * part);
        return a & 0xFF000000 | r << 16 | gr << 8 | bl;
    }

    public static Surface card(int colour) {
        return (context, c) -> raised(context, c.x(), c.y(), c.width(), c.height(), colour);
    }

    /** A small lamp with a soft glow; {@code on} false draws it dark. */
    public static void lamp(GuiGraphics g, int x, int y, int colour, boolean on) {
        g.drawManaged(() -> {
            if (on) g.fill(x - 1, y - 1, x + 5, y + 5, colour & 0x00FFFFFF | 0x45000000);
            g.fill(x, y, x + 4, y + 4, on ? colour : LIGHT_OFF);
            if (on) g.fill(x + 1, y + 1, x + 2, y + 2, mix(colour, 0xFFFFFFFF, 0.6f));
        });
    }

    public static Surface panel(int colour) {
        return (context, c) -> rounded(context, c.x(), c.y(), c.width(), c.height(), colour);
    }

    public static Surface framed(int fill, int border) {
        return (context, c) -> framed(context, c.x(), c.y(), c.width(), c.height(), fill, border);
    }

    /** {@code colour} mixed towards black, for button faces which white text can be read on. */
    public static int shade(int colour, float keep) {
        int r = (int) ((colour >> 16 & 255) * keep);
        int gr = (int) ((colour >> 8 & 255) * keep);
        int b = (int) ((colour & 255) * keep);
        return colour & 0xFF000000 | r << 16 | gr << 8 | b;
    }

    public static void click() {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1f));
    }
}
