package dev.trunkline.shots;

/** Development only: how many buffers were drawn (one upload and one draw call each) while a screen was drawn. */
public final class DrawCount {
    private static int total;
    private static int start;
    private static int screen;
    private static int measures, measuresAtStart, screenMeasures;

    private DrawCount() {
    }

    public static void drawn() {
        total++;
    }

    public static void measured() {
        measures++;
    }

    public static void frameStarts() {
        start = total;
        measuresAtStart = measures;
    }

    public static void frameEnds() {
        screen = total - start;
        screenMeasures = measures - measuresAtStart;
    }

    /** The draws of the last frame of the screen which was shown. */
    public static int screen() {
        return screen;
    }

    /** The texts measured or split in that frame. */
    public static int screenMeasures() {
        return screenMeasures;
    }
}
