package dev.trunkline.client;

/**
 * Sodium before 0.6 replaces the part of the game which Fabric's renderer API hangs on, unless Indium is there to
 * serve it. Cables are built through that API, so without it they are not drawn.
 */
public final class SodiumCheck {
    private SodiumCheck() {
    }

    /** Whether this Sodium version, without Indium, leaves patch cables and cable plugs out. */
    public static boolean needsIndium(String sodiumVersion) {
        var parts = sodiumVersion.split("[.+-]");
        try {
            return Integer.parseInt(parts[0]) == 0 && parts.length > 1 && Integer.parseInt(parts[1]) < 6;
        } catch (NumberFormatException e) {
            // A version which cannot be read is not warned about.
            return false;
        }
    }
}
