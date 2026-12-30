package com.leadsrelay.iam;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Both ways of verifying an email depend on the same single-use registration token. */
@Component
final class RegistrationCodes {
    private static final String ALGORITHM = "HmacSHA256";
    private final SecretKeySpec key;

    RegistrationCodes(@Value("${REGISTRATION_CODE_KEY:}") String encoded) {
        if (encoded.isBlank()) {
            key = null;
            return;
        }
        byte[] bytes = Base64.getDecoder().decode(encoded.strip());
        if (bytes.length < 32) throw new IllegalArgumentException("REGISTRATION_CODE_KEY requires at least 32 random bytes in Base64.");
        key = new SecretKeySpec(bytes, ALGORITHM);
    }

    boolean enabled() { return key != null; }

    String issue(String tokenHash) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            byte[] tag = mac.doFinal(("registration-v1:" + tokenHash).getBytes(StandardCharsets.US_ASCII));
            long number = ByteBuffer.wrap(tag).getLong() & Long.MAX_VALUE;
            return String.format(Locale.ROOT, "%08d", number % 100_000_000);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Registration codes unavailable.", ex);
        }
    }

    boolean matches(String tokenHash, String code) {
        return enabled() && MessageDigest.isEqual(issue(tokenHash).getBytes(StandardCharsets.US_ASCII),
                code.getBytes(StandardCharsets.US_ASCII));
    }
}
