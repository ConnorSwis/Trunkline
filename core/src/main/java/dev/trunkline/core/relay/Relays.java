package dev.trunkline.core.relay;

import java.util.function.Consumer;

/**
 * The network relays which answer on the network. Each listens on {@link #PORT} of its own built-in host
 * ({@code engine.builtinHost(pos)}). A caller says {@code {"trunkline":"relay","t":"hello","id"}}, gets a nonce, and
 * sends {@code {"trunkline":"relay","t":"call","id","nonce","body","proof"}}; see {@link RelayKey}.
 */
public interface Relays {
    int PORT = 5091;

    /** What a relay block is to the network. */
    interface Handler {
        /** The key, or an empty string while the relay has none; then every call is refused. */
        String key();

        /** Does a call whose proof was right: {@code reply.accept(RelayCommands.run(target, body))}. */
        void call(String body, Consumer<String> reply);
    }

    void attach(int hostId, Handler handler);

    void remove(int hostId);
}
