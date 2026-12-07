package com.diagramio.domain.auth;

import com.diagramio.domain.exception.InvalidInputException;
import java.nio.charset.StandardCharsets;

public final class PasswordPolicy {

    public static final int MAX_UTF8_BYTES = 72;

    private PasswordPolicy() {
    }

    /** Checks the UTF-8 byte limit. A null value is left to required-field validation. */
    public static boolean isWithinUtf8ByteLimit(String value, int maxBytes) {
        return value == null || value.getBytes(StandardCharsets.UTF_8).length <= maxBytes;
    }

    public static void requireWithinUtf8ByteLimit(String password) {
        if (!isWithinUtf8ByteLimit(password, MAX_UTF8_BYTES)) {
            throw new InvalidInputException("Password must be at most " + MAX_UTF8_BYTES + " UTF-8 bytes");
        }
    }
}
