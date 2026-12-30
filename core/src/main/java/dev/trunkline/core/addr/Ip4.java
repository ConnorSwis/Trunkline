package dev.trunkline.core.addr;

/** A virtual 32-bit address. Never touches the host network. */
public record Ip4(int value) implements Comparable<Ip4> {
    public static final Ip4 ANY = new Ip4(0);
    public static final Ip4 BROADCAST = new Ip4(-1);
    public static final Ip4 LOOPBACK = of(127, 0, 0, 1);
    /** The registry anycast address. */
    public static final Ip4 REGISTRY = of(10, 255, 0, 53);

    public static Ip4 of(int a, int b, int c, int d) {
        return new Ip4(a << 24 | b << 16 | c << 8 | d);
    }

    /** Strict dotted quad: four decimal parts 0..255, no leading zeros, nothing else. */
    public static Ip4 parse(String text) {
        if (text == null || text.length() < 7 || text.length() > 15) throw invalid(text);
        int value = 0, parts = 0, current = 0, digits = 0;
        for (int i = 0; i <= text.length(); i++) {
            char c = i < text.length() ? text.charAt(i) : '.';
            if (c == '.') {
                if (digits == 0 || current > 255 || ++parts > 4) throw invalid(text);
                value = value << 8 | current;
                current = 0;
                digits = 0;
            } else if (c >= '0' && c <= '9') {
                if (digits == 3 || (digits == 1 && current == 0)) throw invalid(text);
                current = current * 10 + (c - '0');
                digits++;
            } else {
                throw invalid(text);
            }
        }
        if (parts != 4) throw invalid(text);
        return new Ip4(value);
    }

    private static IllegalArgumentException invalid(String text) {
        return new IllegalArgumentException("invalid address");
    }

    @Override
    public int compareTo(Ip4 other) {
        return Integer.compareUnsigned(value, other.value);
    }

    @Override
    public String toString() {
        return (value >>> 24) + "." + (value >>> 16 & 255) + "." + (value >>> 8 & 255) + "." + (value & 255);
    }
}
