package dev.trunkline.mod.block;

import java.util.Locale;

/** A device's own accent colour as it is stored: six hex digits, or absent for none. */
public final class Accent {
    public static final int NONE = -1;

    private Accent() {
    }

    /** The colour in {@code text}, or {@link #NONE}. */
    public static int parse(String text) {
        if (text == null || text.length() != 6) return NONE;
        try {
            return Integer.parseInt(text, 16) & 0xFFFFFF;
        } catch (NumberFormatException e) {
            return NONE;
        }
    }

    public static String format(int rgb) {
        return String.format(Locale.ROOT, "%06x", rgb & 0xFFFFFF);
    }
}
