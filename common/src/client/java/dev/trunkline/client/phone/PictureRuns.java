package dev.trunkline.client.phone;

import java.util.ArrayList;
import java.util.List;

/**
 * A picture of computer characters as rectangles, worked out once: neighbouring cells of one background colour are
 * one rectangle. Places are in half cells across and third cells down, so a cell is 2 by 3; the list goes down the
 * picture row by row, which lets the drawing skip what is out of view.
 */
final class PictureRuns {
    private static final int[] PALETTE = { 0xF0F0F0, 0xF2B233, 0xE57FD8, 0x99B2F2, 0xDEDE6C, 0x7FCC19, 0xF2B2CC,
            0x4C4C4C, 0x999999, 0x4C99B2, 0xB266E5, 0x3366CC, 0x7F664C, 0x57A64E, 0xCC4C4C, 0x111111 };

    record Run(int x, int y, int width, int height, int colour) {
    }

    private PictureRuns() {
    }

    /** The colour of one place of the fg or bg lines, or -1 for none. */
    static int colour(List<String> rows, int row, int col) {
        if (row >= rows.size() || col >= rows.get(row).length()) return -1;
        int index = Character.digit(rows.get(row).charAt(col), 16);
        return index < 0 ? -1 : 0xFF000000 | PALETTE[index];
    }

    static List<Run> of(int columns, List<String> text, List<String> fg, List<String> bg) {
        var out = new ArrayList<Run>();
        for (int row = 0; row < bg.size(); row++) {
            int from = 0;
            int current = -1;
            for (int col = 0; col <= columns; col++) {
                int back = col < columns ? colour(bg, row, col) : -1;
                if (back == current) continue;
                if (current != -1) out.add(new Run(from * 2, row * 3, (col - from) * 2, 3, current));
                current = back;
                from = col;
            }
            if (row >= text.size()) continue;
            for (int col = 0; col < Math.min(columns, text.get(row).length()); col++) {
                char c = text.get(row).charAt(col);
                int front = colour(fg, row, col);
                // The drawing characters of computers: a 2 by 3 block, one bit each (the last is background).
                if (c < 128 || c >= 160 || front == -1) continue;
                for (int bit = 0; bit < 5; bit++) {
                    if ((c - 128 & 1 << bit) != 0) {
                        out.add(new Run(col * 2 + bit % 2, row * 3 + bit / 2, 1, 1, front));
                    }
                }
            }
        }
        return List.copyOf(out);
    }
}
