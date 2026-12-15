package com.leadsrelay.iam;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class MetaWebhookAuth {
    private final String secret;
    private final String verifyToken;

    MetaWebhookAuth(@Value("${app.meta-app-secret:}") String secret,
                    @Value("${app.meta-webhook-verify-token:}") String verifyToken) {
        this.secret = secret;
        this.verifyToken = verifyToken;
    }

    String verify(String mode, String challenge, String supplied) {
        if (!"subscribe".equals(mode) || challenge == null || supplied == null || verifyToken.isBlank()
                || !MessageDigest.isEqual(verifyToken.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CALLBACK_VERIFICATION_FAILED", "Meta callback verification failed");
        }
        return challenge;
    }

    void authenticate(String signature, byte[] raw) {
        if (!secret.isBlank() && signature != null && signature.length() == 71 && signature.startsWith("sha256=")) {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
                if (MessageDigest.isEqual(mac.doFinal(raw), HexFormat.of().parseHex(signature, 7, 71))) return;
            } catch (IllegalArgumentException malformed) {
                // The signature header must contain exactly one hexadecimal digest.
            } catch (GeneralSecurityException unavailable) {
                throw new IllegalStateException("Cannot validate the webhook signature", unavailable);
            }
        }
        throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE", "Invalid webhook signature");
    }
}
