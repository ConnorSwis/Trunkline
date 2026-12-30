package dev.trunkline.mod.fax;

import java.util.List;
import net.minecraft.core.BlockPos;

/**
 * Everything the screen of a fax machine shows. {@code line} is "none" (no number), "registering" or "online";
 * {@code signup} is "", "pending" or why it failed; {@code printer} is {@link FaxBlockEntity#printer()}.
 */
public record FaxView(BlockPos pos, boolean manage, String number, String line, String signup, String printer,
        String document, int documentPages, String documentProblem, int forwarding, boolean knownOnly,
        List<Arrival> received, List<Outgoing> sent, List<Contact> contacts, List<String> blocked,
        List<String> reading, boolean autoPrint, List<Grant> grants, boolean passwordSet) {
    /** A view which does not say whether there is a password. */
    public FaxView(BlockPos pos, boolean manage, String number, String line, String signup, String printer,
            String document, int documentPages, String documentProblem, int forwarding, boolean knownOnly,
            List<Arrival> received, List<Outgoing> sent, List<Contact> contacts, List<String> blocked,
            List<String> reading, boolean autoPrint, List<Grant> grants) {
        this(pos, manage, number, line, signup, printer, document, documentPages, documentProblem, forwarding,
                knownOnly, received, sent, contacts, blocked, reading, autoPrint, grants, false);
    }

    /** Automatic printing on and no computers. */
    public FaxView(BlockPos pos, boolean manage, String number, String line, String signup, String printer,
            String document, int documentPages, String documentProblem, int forwarding, boolean knownOnly,
            List<Arrival> received, List<Outgoing> sent, List<Contact> contacts, List<String> blocked,
            List<String> reading) {
        this(pos, manage, number, line, signup, printer, document, documentPages, documentProblem, forwarding,
                knownOnly, received, sent, contacts, blocked, reading, true, List.of());
    }

    /** A received fax, newest first. */
    public record Arrival(int seq, String from, String title, int pages, int printed, long at, boolean verified) {
    }

    public record Outgoing(String to, String title, int pages, long at, String state) {
    }

    public record Contact(String name, String number) {
    }

    /** The rights of one computer; only sent to who may change them. */
    public record Grant(int computer, int mask) {
    }
}
