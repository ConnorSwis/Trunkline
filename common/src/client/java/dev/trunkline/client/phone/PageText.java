package dev.trunkline.client.phone;

import java.util.Locale;

/** The small decisions of the new pages which need no screen, so that they can be tested. */
final class PageText {
    private PageText() {
    }

    /** A code as typed, without the blanks and dashes people put into codes. */
    static String code(String typed) {
        return typed.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    /** Whether something typed can be a homepage: a name or an address without blanks, at most 256 long. */
    static boolean homepage(String typed) {
        var url = typed.strip();
        return !url.isEmpty() && url.length() <= 256 && url.chars().noneMatch(Character::isWhitespace)
                && (url.indexOf('.') > 0 || url.contains("://"));
    }

    /** Whether a click selects all of the field: the one which enters the address line, not those after it. */
    static boolean selectsAll(String id, boolean entered, int button) {
        return entered && button == 0 && "url-box".equals(id);
    }

    /** Whether a print job can still change. */
    static boolean active(String state) {
        return state.equals("waiting") || state.equals("printing") || state.equals("held");
    }
}
