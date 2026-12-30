package dev.trunkline.mod.gui.phone.page;

import java.util.List;

/**
 * The SIM page. Supplier: carrier ({@code Sims.view}). {@code state} is "none", "blank", "active", "replaced" or
 * "offline"; {@code hasSimItem} says whether a SIM lies in the inventory to insert; {@code builtinNumber} is the
 * number the phone holds itself, which {@code Move} puts on a blank SIM. While {@code hello}, the page says what
 * the card has set up: {@code name} may be empty; {@code wifi} and {@code contacts} are names only; {@code waiting}
 * says that something will be finished when there is a signal.
 */
public record SimView(boolean inserted, boolean hasSimItem, String state, String number, String domain,
        String exchange, String builtinNumber, String problem, boolean hello, String name, List<String> wifi,
        String home, List<String> contacts, boolean waiting) implements PageView {
    public static final SimView EMPTY = of(false, false, "none", "", "", "", "", "");

    /** Without anything to greet with. */
    public static SimView of(boolean inserted, boolean hasSimItem, String state, String number, String domain,
            String exchange, String builtinNumber, String problem) {
        return new SimView(inserted, hasSimItem, state, number, domain, exchange, builtinNumber, problem, false, "",
                List.of(), "", List.of(), false);
    }
}
