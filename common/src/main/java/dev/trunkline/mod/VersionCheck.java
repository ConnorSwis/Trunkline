package dev.trunkline.mod;

/**
 * A client of another Trunkline version is turned away while it joins, with one line which names both versions.
 * Nothing is sent: each side only says during the configuration phase which version it can speak to.
 *
 * <p>On Fabric the version is part of a channel name which the client declares; on NeoForge it is the version of a
 * channel, which NeoForge compares itself. Keep the channel name and the sentences: an older build is told apart
 * by them.
 */
public final class VersionCheck {
    /** The path of the channel: whole on NeoForge, followed by the version on Fabric. */
    public static final String CHANNEL = "version";
    public static final String FABRIC_PREFIX = CHANNEL + "/";

    private VersionCheck() {
    }

    /** The version as it may stand in a channel name. */
    public static String inChannel(String version) {
        return version.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
    }

    /**
     * What a client is told, or null if it may join. {@code theirs} is what the client declared, null for none:
     * it has no Trunkline, or one from before this check. Not translated, because such a client has no text for it.
     */
    public static String refusal(String mine, String theirs) {
        if (theirs == null) {
            return "This server needs Trunkline " + mine + ". Your game has no Trunkline, or an older one: install "
                    + mine + ".";
        }
        return theirs.equals(inChannel(mine)) ? null
                : "Trunkline versions differ: the server has " + mine + ", your game has " + theirs
                        + ". Install the same version on both.";
    }
}
