package dev.trunkline.mod.gui.phone.page;

/** A click of the holder on one of the pages; the server checks it again. */
public sealed interface PageAction {
    record Sim(SimAction action) implements PageAction {
    }

    record Apps(AppsAction action) implements PageAction {
    }

    record Suggest(SuggestAction action) implements PageAction {
    }
}
