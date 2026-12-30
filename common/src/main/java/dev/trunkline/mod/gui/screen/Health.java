package dev.trunkline.mod.gui.screen;

import java.util.List;

/** The status pill and sentence of a screen, and what is wrong. */
public record Health(Level level, Msg sentence, List<Problem> problems) {
    public enum Level {
        ONLINE, ATTENTION, OFF
    }

    /** A translation key and what goes into it; an argument starting with {@code @} is itself a key. */
    public record Msg(String key, List<String> args) {
        public static Msg of(String key, Object... args) {
            return new Msg("gui.trunkline." + key,
                    java.util.Arrays.stream(args).map(String::valueOf).toList());
        }
    }

    /** What the button of a problem card does. */
    public enum Fix {
        ENABLE_PORT, ENABLE_ALL, AUTO_ADDRESS, DHCP_ON, SHOW_PORTS, SHOW_HELP,
        /** A warning with nothing to press. */
        NONE
    }

    public record Problem(Msg text, Fix fix, int port) {
    }
}
