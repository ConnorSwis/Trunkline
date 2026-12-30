package dev.trunkline.core.engine;

public enum Proto {
    DATAGRAM, STREAM, ICMP, DHCP;

    private final String ruleName = name().toLowerCase(java.util.Locale.ROOT);

    public String ruleName() {
        return ruleName;
    }
}
