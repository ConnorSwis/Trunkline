package dev.trunkline.mod.cell.web;

/**
 * The form fields which give a site something the phone can sense: {@code <input type="location">},
 * {@code type="signal"} and {@code type="item"}. A page can only ask. A value exists after the holder pressed the
 * field's button, and it is sent only after the holder confirmed exactly that value; the server makes it, never
 * the site and never the client.
 *
 * <p>Submitted as ordinary form text: location {@code x,y,z,dimension}; signal {@code name,kind,strength} (kind
 * "ap", "tower" or "none", strength 0 to 4; the name may itself hold commas, so read from the right); item
 * {@code id,count} of the main hand ({@code minecraft:air,0} when empty). A field nobody shared is sent empty.
 *
 * <p>On the page an offered value is written {@code serial|site|value} into the field: the serial so that the screen
 * notices a second reading which equals the first, the site so that the holder is told where the form goes.
 */
public final class Senses {
    public static final String LOCATION = "location";
    public static final String SIGNAL = "signal";
    public static final String ITEM = "item";

    private Senses() {
    }

    public static boolean is(String type) {
        return type.equals(LOCATION) || type.equals(SIGNAL) || type.equals(ITEM);
    }

    public static String location(int x, int y, int z, String dimension) {
        return x + "," + y + "," + z + "," + dimension;
    }

    public static String signal(String name, String kind, int strength) {
        return strength <= 0 ? ",none,0" : name + "," + kind + "," + Math.min(4, strength);
    }

    public static String item(String id, int count) {
        return count <= 0 ? "minecraft:air,0" : id + "," + count;
    }

    /** How a value is written into its field, with the site which the form goes to. */
    public static String offered(int serial, String site, String value) {
        return serial + "|" + site + "|" + value;
    }

    /** The value in an offered field, or "" if the text is not one. */
    public static String value(String offered) {
        int bar = offered.indexOf('|', offered.indexOf('|') + 1);
        return serial(offered) == 0 || bar < 0 ? "" : offered.substring(bar + 1);
    }

    /** The site in an offered field: a host name for a secure one, else {@code http://host}. */
    public static String site(String offered) {
        int from = offered.indexOf('|') + 1;
        int bar = offered.indexOf('|', from);
        return serial(offered) == 0 || bar < 0 ? "" : offered.substring(from, bar);
    }

    /** The serial of an offered field, or 0. */
    public static int serial(String offered) {
        int bar = offered.indexOf('|');
        if (bar <= 0 || bar > 9) return 0;
        for (int i = 0; i < bar; i++) {
            if (!Character.isDigit(offered.charAt(i))) return 0;
        }
        return Integer.parseInt(offered.substring(0, bar));
    }
}
