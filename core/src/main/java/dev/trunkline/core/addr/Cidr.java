package dev.trunkline.core.addr;

/** An address with a prefix length. {@link #address} keeps its host bits (an interface address). */
public record Cidr(Ip4 address, int prefix) {
    public Cidr {
        if (address == null || prefix < 0 || prefix > 32) throw new IllegalArgumentException("invalid prefix");
    }

    public static Cidr parse(String text) {
        int slash = text == null ? -1 : text.indexOf('/');
        if (slash < 0) throw new IllegalArgumentException("missing prefix length");
        String length = text.substring(slash + 1);
        if (length.isEmpty() || length.length() > 2 || !length.chars().allMatch(c -> c >= '0' && c <= '9')
                || (length.length() == 2 && length.charAt(0) == '0')) {
            throw new IllegalArgumentException("invalid prefix length");
        }
        return new Cidr(Ip4.parse(text.substring(0, slash)), Integer.parseInt(length));
    }

    public int mask() {
        return prefix == 0 ? 0 : -1 << (32 - prefix);
    }

    public Ip4 network() {
        return new Ip4(address.value() & mask());
    }

    public Ip4 broadcast() {
        return new Ip4(address.value() | ~mask());
    }

    /** The same prefix with the host bits cleared. */
    public Cidr canonical() {
        return new Cidr(network(), prefix);
    }

    public boolean contains(Ip4 other) {
        return (other.value() & mask()) == (address.value() & mask());
    }

    public boolean contains(Cidr other) {
        return other.prefix >= prefix && contains(other.address);
    }

    public boolean overlaps(Cidr other) {
        return contains(other) || other.contains(this);
    }

    /** Whether {@link #address} is usable by a device (not the network or broadcast address). */
    public boolean isHostAddress() {
        return prefix >= 31 || (!address.equals(network()) && !address.equals(broadcast()));
    }

    @Override
    public String toString() {
        return address + "/" + prefix;
    }
}
