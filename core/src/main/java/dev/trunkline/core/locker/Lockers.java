package dev.trunkline.core.locker;

import java.util.function.Consumer;

/**
 * The lockers which answer on the network. Each listens on {@link #PORT} of its own built-in host. A caller says
 * {@code {"trunkline":"locker","t":"hello","id"}}, gets a nonce, and sends
 * {@code {"trunkline":"locker","t":"call","id","nonce","body","proof"}}; see {@link LockerKey}.
 */
public interface Lockers {
    int PORT = 5075;

    /** What a locker is to the network. */
    interface Handler {
        /** The key, or an empty string while the locker has none. */
        String key();

        /** Does a call whose proof was right; see {@link LockerCommands}. */
        void call(String body, Consumer<String> reply);
    }

    void attach(int hostId, Handler handler);

    void remove(int hostId);
}
