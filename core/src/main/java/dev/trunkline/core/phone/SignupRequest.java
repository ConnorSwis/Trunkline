package dev.trunkline.core.phone;

import dev.trunkline.core.engine.NetException;

/**
 * What a phone sends to get a number: the salt and verifier of a password it made up itself (the password
 * never crosses the network), and optionally the account it would like and a name for the directory.
 */
public record SignupRequest(String account, byte[] salt, int iterations, byte[] verifier, String name) {
    public SignupRequest {
        if (account != null && !PhoneNames.isNumber(account)) throw invalid("account has the same syntax as a number");
        if (salt == null || salt.length < 8 || salt.length > 32) throw invalid("salt must be 8..32 bytes");
        if (iterations < 1 || iterations > PhoneEndpoint.MAX_ITERATIONS) throw invalid("bad iteration count");
        if (verifier == null || verifier.length != 32) throw invalid("verifier must be 32 bytes");
        if (name != null && !name.matches("[\\x20-\\x7e]{1,32}")) throw invalid("a name is 1..32 plain characters");
        salt = salt.clone();
        verifier = verifier.clone();
    }

    private static NetException invalid(String message) {
        return new NetException("invalid", message);
    }
}
