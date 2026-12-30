package dev.trunkline.core.addr;

/** Persistent 48-bit identity of a network device. */
public record DeviceId(long value) implements Comparable<DeviceId> {
    public DeviceId {
        if (value < 0 || value > 0xFFFF_FFFF_FFFFL) throw new IllegalArgumentException("invalid device id");
    }

    public static DeviceId parse(String text) {
        if (text == null || text.length() != 17) throw new IllegalArgumentException("invalid device id");
        long value = 0;
        for (int i = 0; i < 17; i++) {
            char c = text.charAt(i);
            if (i % 3 == 2) {
                if (c != ':') throw new IllegalArgumentException("invalid device id");
                continue;
            }
            int digit = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : -1;
            if (digit < 0) throw new IllegalArgumentException("invalid device id");
            value = value << 4 | digit;
        }
        return new DeviceId(value);
    }

    @Override
    public int compareTo(DeviceId other) {
        return Long.compare(value, other.value);
    }

    @Override
    public String toString() {
        var out = new StringBuilder(17);
        for (int shift = 40; shift >= 0; shift -= 8) {
            int b = (int) (value >>> shift) & 255;
            out.append(Character.forDigit(b >> 4, 16)).append(Character.forDigit(b & 15, 16));
            if (shift > 0) out.append(':');
        }
        return out.toString();
    }
}
