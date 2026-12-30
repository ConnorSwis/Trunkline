package dev.trunkline.mod.gui.phone.page;

/** Supplier: carrier ({@code Sims.act}). Signing up with a SIM inserted is the existing sign-up. */
public sealed interface SimAction {
    record Insert() implements SimAction {
    }

    record Eject() implements SimAction {
    }

    /** Moves the phone's own number onto the blank SIM inserted. */
    record Move() implements SimAction {
    }

    /** An operator's one-time code for a number. */
    /** The page saying what the card set up has been read. */
    record Done() implements SimAction {
    }

    record Activate(String exchange, String code) implements SimAction {
        @Override
        public String toString() {
            return "Activate[exchange=" + exchange + "]";
        }
    }
}
