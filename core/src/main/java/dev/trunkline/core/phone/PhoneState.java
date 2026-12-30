package dev.trunkline.core.phone;

import java.util.Locale;

/** Call states of docs/LUA_API.md. ENDED and BUSY are shown for a few seconds, then IDLE. */
public enum PhoneState {
    IDLE, DIALING, RINGING_OUT, RINGING_IN, ACTIVE, ENDED, BUSY;

    /** The Lua name. */
    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }
}
