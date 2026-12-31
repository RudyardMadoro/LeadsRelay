package com.leadsrelay.iam;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class CredentialCipher {
    private final byte[] context;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();
    private final boolean productionKey;

    @org.springframework.beans.factory.annotation.Autowired
    CredentialCipher(@Value("${app.credential-encryption-key:local-development-key-change-me}") String material) {
        this(material,"LeadsRelay/Meta/v1");
    }
    CredentialCipher(String material,String domain) {
        this.context=domain.getBytes(StandardCharsets.UTF_8);
        this.productionKey = material.strip().length() >= 32 && !"local-development-key-change-me".equals(material);
        try {
            this.key = new SecretKeySpec(MessageDigest.getInstance("SHA-256")
                .digest(material.getBytes(StandardCharsets.UTF_8)), "AES");
        } catch (Exception e) {
            throw new IllegalStateException("Credential encryption is unavailable", e);
        }
    }

    @Value("${PLATFORM_MFA_ENCRYPTION_KEY:}") private String platformKey="";

    // Existing installations can keep reading their Meta assets when enabling MFA.
    CredentialCipher forPlatform() {
        if(platformKey.isBlank()) return this;
        var separate=new CredentialCipher(platformKey);
        if(!separate.hasProductionKey()) throw new IllegalStateException("Use a strong, private platform MFA key.");
        return separate;
    }

    boolean hasProductionKey() { return productionKey; }

    String encrypt(String cleartext) {
        if (cleartext == null || cleartext.isBlank()) throw new IllegalArgumentException("Credential is required");
        try {
            byte[] iv = new byte[12]; random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            cipher.updateAAD(context);
            byte[] encrypted = cipher.doFinal(cleartext.getBytes(StandardCharsets.UTF_8));
            byte[] packed = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, packed, 0, iv.length);
            System.arraycopy(encrypted, 0, packed, iv.length, encrypted.length);
            return "v1:" + Base64.getEncoder().encodeToString(packed);
        } catch (Exception e) {
            throw new IllegalStateException("Credential encryption failed", e);
        }
    }

    String decrypt(String protectedValue) {
        if (protectedValue == null || !protectedValue.startsWith("v1:"))
            throw new IllegalStateException("Connector credential must be reconnected");
        try {
            byte[] packed = Base64.getDecoder().decode(protectedValue.substring(3));
            if (packed.length < 29) throw new IllegalArgumentException("Invalid encrypted credential");
            byte[] iv = java.util.Arrays.copyOfRange(packed, 0, 12);
            byte[] encrypted = java.util.Arrays.copyOfRange(packed, 12, packed.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            cipher.updateAAD(context);
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Connector credential must be reconnected");
        }
    }
}
