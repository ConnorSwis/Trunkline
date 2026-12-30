package dev.trunkline.mod.fax;

/** What a player does on the screen of a fax machine. Nothing in it is trusted. */
public sealed interface FaxAction {
    /** Sends the fax chosen with {@link Forward}, or else the document in the slot. */
    record Send(String to) implements FaxAction {
    }

    record SaveContact(String name, String number) implements FaxAction {
    }

    record DeleteContact(String name) implements FaxAction {
    }

    /** Shows the pages of a received fax; 0 closes it. */
    record Read(int seq) implements FaxAction {
    }

    /** Chooses a received fax as what to send; 0 goes back to the document slot. */
    record Forward(int seq) implements FaxAction {
    }

    record Delete(int seq) implements FaxAction {
    }

    /** Prints a received fax, once more if it has come out already. */
    record PrintAgain(int seq) implements FaxAction {
    }

    record Block(String number) implements FaxAction {
    }

    record Unblock(String number) implements FaxAction {
    }

    record KnownOnly(boolean on) implements FaxAction {
    }

    record SignUp(String exchange) implements FaxAction {
    }

    record SetNumber(String number, String domain, String exchange, String account, String password)
            implements FaxAction {
    }

    record RemoveNumber() implements FaxAction {
    }

    /** Whether arriving faxes are printed by themselves. */
    record AutoPrint(boolean on) implements FaxAction {
    }

    /** Gives a computer exactly the rights of {@code mask} (send 1, receive 2, read 4, admin 8); 0 removes it. */
    record SetGrant(int computer, int mask) implements FaxAction {
    }

    /** Forgets that this player has typed the machine's password. */
    record LockNow() implements FaxAction {
    }
}
