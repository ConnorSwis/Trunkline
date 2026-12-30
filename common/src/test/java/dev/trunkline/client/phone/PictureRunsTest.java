package dev.trunkline.client.phone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Neighbouring cells of one colour are drawn as one rectangle. */
class PictureRunsTest {
    @Test
    void oneColourAcrossIsOneRun() {
        var runs = PictureRuns.of(80, List.of(" ".repeat(80)), List.of("0".repeat(80)), List.of("b".repeat(80)));
        assertEquals(List.of(new PictureRuns.Run(0, 0, 160, 3, 0xFF3366CC)), runs);
    }

    @Test
    void gapsAndChangesEndARun() {
        var runs = PictureRuns.of(5, List.of("     "), List.of("00000"), List.of("ee ef"));
        assertEquals(List.of(new PictureRuns.Run(0, 0, 4, 3, 0xFFCC4C4C), new PictureRuns.Run(6, 0, 2, 3,
                0xFFCC4C4C), new PictureRuns.Run(8, 0, 2, 3, 0xFF111111)), runs);
    }

    @Test
    void drawingCharactersAreSmallBlocksOverTheBackground() {
        // 128 + 1 + 16: the top left block and the bottom left one.
        var runs = PictureRuns.of(1, List.of(" ", "\u0091"), List.of("0", "0"), List.of("f", "f"));
        assertEquals(new PictureRuns.Run(0, 3, 2, 3, 0xFF111111), runs.get(1));
        assertTrue(runs.contains(new PictureRuns.Run(0, 3, 1, 1, 0xFFF0F0F0)));
        assertTrue(runs.contains(new PictureRuns.Run(0, 5, 1, 1, 0xFFF0F0F0)));
        assertEquals(4, runs.size());
    }

    @Test
    void shortOrMissingLinesDrawNothing() {
        assertEquals(List.of(), PictureRuns.of(3, List.of(), List.of(), List.of("   ")));
        assertEquals(1, PictureRuns.of(3, List.of(), List.of(), List.of("0")).size());
    }
}
