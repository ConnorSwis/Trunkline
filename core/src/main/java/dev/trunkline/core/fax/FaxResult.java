package dev.trunkline.core.fax;

/**
 * How sending ended. {@code error} is null if the other machine stored the fax; then {@code receipt} says
 * whether a signature of its exchange proves the delivery, and {@code token} is then that signed receipt (else
 * null), so that the sender can show it to others.
 */
public record FaxResult(String id, String to, String error, boolean receipt, String token) {
    public boolean ok() {
        return error == null;
    }
}
