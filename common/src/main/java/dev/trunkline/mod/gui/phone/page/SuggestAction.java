package dev.trunkline.mod.gui.phone.page;

/** Supplier: phone. {@code kind} is "home", "search", "directory" or "server". */
public sealed interface SuggestAction {
    record Use(String kind) implements SuggestAction {
    }

    record Dismiss(String kind) implements SuggestAction {
    }

    /** "" removes the homepage. */
    record SetHome(String url) implements SuggestAction {
    }
}
