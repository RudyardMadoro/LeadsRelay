package com.leadsrelay.iam;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
class PaymentPolicy {
    @Value("${PAYMENTS_ENABLED:false}") boolean enabled;
    @Value("${PAYMENTS_DEFAULT_PROVIDER:PAYSTACK}") String provider;
    @Value("${PAYMENTS_MODE:TEST}") String mode;
    @Value("${PAYMENTS_LIVE_ENABLED:false}") boolean live;
    @Value("${PAYMENT_COLLECTIONS_ENABLED:false}") boolean collections;
    @Value("${PAYMENT_COLLECTION_BATCH_SIZE:100}") int batch;
    @Value("${PAYMENT_RETRY_DAYS:1,3,7}") List<Integer> days;
    @Value("${PAYMENT_MAX_RETRIES:3}") int retries;
    @Value("${PAYMENT_GRACE_PERIOD_DAYS:-1}") int grace;
    @Value("${PAYMENT_SUSPEND_DAY:14}") int suspend;
    @Value("${PAYMENT_CARD_REMINDER_DAYS:30}") int reminder;
    @Value("${PAYMENT_CONSENT_VERSION:v1}") String terms;
    @Value("${PAYMENT_KEY_ID:1}") String keyId;
    @Value("${PAYMENT_ENCRYPTION_KEY:}") String key;
    @Value("${PAYMENT_PREVIOUS_KEY_ID:}") String oldId;
    @Value("${PAYMENT_PREVIOUS_ENCRYPTION_KEY:}") String oldKey;
    @Value("${PAYMENT_RECONCILIATION_DAYS:7}") int lookback;
    @Value("${PAYMENT_WEBHOOK_MAX_ATTEMPTS:5}") int webhookAttempts;

    int graceDays(int configured) { return enabled?(grace<0?configured:grace)+1:configured; }
    int retryDay(int number,String reason) {
        return Set.of("INSUFFICIENT_FUNDS","TEMPORARY").contains(reason) && number<=Math.min(days.size(),retries)
            ?days.get(number-1):-1;
    }
    void validate(Environment env) {
        var errors = new ArrayList<String>();
        if (!Set.of("TEST","LIVE").contains(mode) || live != mode.equals("LIVE"))
            errors.add("PAYMENTS_MODE must be TEST or LIVE and agree with PAYMENTS_LIVE_ENABLED.");
        if (!live && !env.acceptsProfiles(Profiles.of("(local | test) & !prod & !production")))
            errors.add("TEST requires local or test in SPRING_PROFILES_ACTIVE and excludes prod and production.");
        if (live && env.acceptsProfiles(Profiles.of("test | local")))
            errors.add("LIVE excludes local and test in SPRING_PROFILES_ACTIVE.");
        if (env.getProperty("app.billing-sandbox", Boolean.class, false))
            errors.add("Set APP_BILLING_SANDBOX=false for gateway payments.");
        if (env.getProperty("app.billing-demo", Boolean.class, false))
            errors.add("Set APP_BILLING_DEMO=false for gateway payments.");
        if (key.strip().length() < 32)
            errors.add("PAYMENT_ENCRYPTION_KEY requires at least 32 characters.");
        if (!keyId.matches("[a-zA-Z0-9_-]+"))
            errors.add("PAYMENT_KEY_ID must contain only letters, digits, underscores or hyphens.");
        if (!oldKey.isEmpty() && (oldKey.strip().length() < 32 || oldId.equals(keyId) || oldId.isBlank()))
            errors.add("PAYMENT_PREVIOUS_ENCRYPTION_KEY requires at least 32 characters and a distinct PAYMENT_PREVIOUS_KEY_ID.");
        if (batch < 1 || batch > 100) errors.add("PAYMENT_COLLECTION_BATCH_SIZE must be 1 to 100.");
        if (retries < 0 || retries > 3) errors.add("PAYMENT_MAX_RETRIES must be 0 to 3.");
        if (grace < -1 || grace >= suspend || suspend < 1)
            errors.add("PAYMENT_SUSPEND_DAY must be positive and follow PAYMENT_GRACE_PERIOD_DAYS (minimum -1).");
        if (reminder < 0) errors.add("PAYMENT_CARD_REMINDER_DAYS must be nonnegative.");
        if (terms.isBlank()) errors.add("PAYMENT_CONSENT_VERSION is required.");
        if (lookback < 1 || lookback > 1000) errors.add("PAYMENT_RECONCILIATION_DAYS must be 1 to 1000.");
        if (webhookAttempts < 1) errors.add("PAYMENT_WEBHOOK_MAX_ATTEMPTS must be positive.");
        int previous=0;
        for(int day:days) {
            if (day <= previous || day >= suspend) {
                errors.add("PAYMENT_RETRY_DAYS must increase from a positive day and precede PAYMENT_SUSPEND_DAY.");
                break;
            }
            previous=day;
        }
        if (!errors.isEmpty()) throw new IllegalStateException("Invalid payment configuration. " + String.join(" ", errors));
    }
}
