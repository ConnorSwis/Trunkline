package dev.trunkline.mod.gui.phone.page;

/**
 * What the network and the server suggest and what the holder chose. Supplier: phone. Suggested values are "" when
 * there are none or the holder dismissed them.
 */
public record SuggestView(String home, String search, String directory, String serverSearch, String chosenHome,
        String chosenSearch) implements PageView {
    public static final SuggestView EMPTY = new SuggestView("", "", "", "", "", "");
}
