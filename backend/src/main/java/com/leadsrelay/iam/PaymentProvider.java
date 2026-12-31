package com.leadsrelay.iam;

import java.util.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.context.annotation.Profile;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Adapters map a verified provider outcome to a transition. No public redirect is settlement evidence. */
interface PaymentProvider {
    String name();
    Set<String> outcomes();
    record Intent(String method,BigDecimal amount,String currency,LocalDate date) {}
    Intent initiate(PaymentService.Submission input,JsonNode invoice,JsonNode settings,LocalDate today);
    default boolean acceptsEvidence() { return false; }
    default String verify(String outcome,boolean operator) {
        if(outcome==null || !outcomes().contains(outcome)) throw BillingStore.bad("Unsupported payment event.");
        return outcome;
    }

    @Component
    class Manual implements PaymentProvider {
        public String name() { return "MANUAL"; }
        public boolean acceptsEvidence() { return true; }
        public Intent initiate(PaymentService.Submission input,JsonNode invoice,JsonNode settings,LocalDate today) {
            for(var m:settings.path("methods")) if(m.asText().equals(input.method()))
                return new Intent(input.method(),input.amount(),input.currency(),input.date());
            throw BillingStore.bad("Unsupported payment method.");
        }
        public Set<String> outcomes() { return Set.of("APPROVED","REJECTED"); }
        public String verify(String outcome,boolean operator) {
            if(!operator) throw BillingStore.bad("Operator review required.");
            return PaymentProvider.super.verify(outcome,true);
        }
    }

    @Component
    @Profile("local & !production & !prod")
    @ConditionalOnProperty(name="app.billing-sandbox",havingValue="true")
    class Sandbox implements PaymentProvider {
        public String name() { return "SANDBOX"; }
        public Intent initiate(PaymentService.Submission input,JsonNode invoice,JsonNode settings,LocalDate today) {
            return new Intent("Sandbox",invoice.get("balance").decimalValue(),invoice.get("currency").asText(),today);
        }
        public Set<String> outcomes() { return Set.of("PENDING","APPROVED","CANCELLED","FAILED"); }
    }
}
