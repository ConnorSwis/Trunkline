package dev.trunkline.mod.gui.services;

/** Everything these screens can ask the server to do. Nothing in one is trusted. */
public sealed interface ServiceAction {
    record Close() implements ServiceAction {
    }

    /** Look a name up; anybody may, as any computer can. */
    record Search(String name) implements ServiceAction {
    }

    /** Operators only. */
    record DeleteDomain(String name) implements ServiceAction {
    }

    /** Operators only: takes back the last deletion of this session. */
    record RestoreDomain() implements ServiceAction {
    }

    /** An empty password removes it. */
    record SetPassword(String password) implements ServiceAction {
    }

    /** Operators only, as with the command. */
    record SetRack(boolean enabled) implements ServiceAction {
    }

    /** Forgets that this player has typed the device's password. */
    record LockNow() implements ServiceAction {
    }
}
