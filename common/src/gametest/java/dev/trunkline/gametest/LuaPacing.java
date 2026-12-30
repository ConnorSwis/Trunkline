package dev.trunkline.gametest;

import java.util.concurrent.locks.LockSupport;
import net.minecraft.gametest.framework.GameTestHelper;

/**
 * The GameTest server does not sleep between ticks, so tick-based timeouts expire before Lua threads have had time
 * to run. These helpers give the computer threads real time while a test waits. Use them for anything which waits
 * on Lua, together with a generous {@code timeoutTicks} such as {@link #TIMEOUT_TICKS}.
 */
public final class LuaPacing {
    /** With {@link #PARK_NANOS} per tick this is at least 20 seconds of real time. */
    public static final int TIMEOUT_TICKS = 2000;
    private static final long PARK_NANOS = 10_000_000L;

    private LuaPacing() {
    }

    /** Wraps an assertion for use with {@code succeedWhen} or a sequence's {@code thenWaitUntil}. */
    public static Runnable paced(Runnable assertion) {
        return () -> {
            LockSupport.parkNanos(PARK_NANOS);
            assertion.run();
        };
    }

    /** {@link GameTestHelper#succeedWhen} with real time between attempts. */
    public static void succeedWhen(GameTestHelper helper, Runnable assertion) {
        helper.succeedWhen(paced(assertion));
    }
}
