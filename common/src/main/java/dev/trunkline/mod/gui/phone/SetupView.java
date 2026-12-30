package dev.trunkline.mod.gui.phone;

/**
 * What the cellphone needs for "Set up this phone" and for the search box of the browser's start page. Strings are
 * never null. {@code replaces} is the number the phone has now; {@code engine} is the one in use ("" for none),
 * {@code chosen} the holder's own and {@code suggested} the server's.
 */
public record SetupView(String phone, String phase, String host, String domain, String name,
        String number, String replaces, String error, String numberResult,
        String engine, String chosen, String suggested) {
    public static SetupView none(String phone) {
        return new SetupView(phone, "", "", "", "", "", "", "", "", "", "", "");
    }
}
