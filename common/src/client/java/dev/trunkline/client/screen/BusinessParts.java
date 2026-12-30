package dev.trunkline.client.screen;

import static dev.trunkline.client.ui.Theme.t;

import net.minecraft.network.chat.Component;

/**
 * Rates and amounts of transit and leases as a player types them: kB a second and MB, empty for no limit.
 *
 * <p>Owner: carrier.
 */
final class BusinessParts {
    private static final long MAX_KB = 1_000_000;
    private static final long MAX_MB = 1_000_000_000;

    private BusinessParts() {
    }

    /** The number typed, 0 for an empty box, -1 for anything else. */
    private static long typed(String text, long max) {
        var value = text.strip();
        if (value.isEmpty()) return 0;
        if (!value.matches("[0-9]{1,10}")) return -1;
        long number = Long.parseLong(value);
        return number >= 1 && number <= max ? number : -1;
    }

    static Component rateProblem(String text) {
        return typed(text, MAX_KB) < 0 ? t("business.invalid_number") : null;
    }

    static Component dataProblem(String text) {
        return typed(text, MAX_MB) < 0 ? t("business.invalid_number") : null;
    }

    /** Bytes a second, 0 for no limit. */
    static long rate(String text) {
        return Math.max(0, typed(text, MAX_KB)) * 1000;
    }

    /** Bytes, -1 for no limit. */
    static long data(String text) {
        long megabytes = typed(text, MAX_MB);
        return megabytes <= 0 ? -1 : megabytes * 1_000_000;
    }

    static String rateText(long rate) {
        return rate <= 0 ? "" : Long.toString(Math.max(1, rate / 1000));
    }

    static String dataText(long bytes) {
        return bytes < 0 ? "" : Long.toString(bytes / 1_000_000);
    }

    /** "20.0 kB/s . 5.0 MB left" or "no limits". */
    static Component limits(long rate, long data) {
        if (rate <= 0 && data < 0) return t("business.unlimited");
        if (rate <= 0) return t("business.data_left", NetScreen.bytes(data));
        if (data < 0) return t("business.rate", NetScreen.bytes(rate));
        return NetScreen.joined(t("business.rate", NetScreen.bytes(rate)), t("business.data_left", NetScreen.bytes(data)));
    }
}
