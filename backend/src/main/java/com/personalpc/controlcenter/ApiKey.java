package com.personalpc.controlcenter;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class ApiKey {
    private final byte[] expected;

    ApiKey(@Value("${control-center.api-key}") String key) {
        if (key.isBlank()) {
            throw new IllegalArgumentException("CONTROL_CENTER_API_KEY must not be blank");
        }
        expected = key.getBytes(StandardCharsets.UTF_8);
    }

    boolean matches(String supplied) {
        return supplied != null
                && MessageDigest.isEqual(expected, supplied.getBytes(StandardCharsets.UTF_8));
    }
}
