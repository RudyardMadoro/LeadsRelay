package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class PaymentPolicyTests {
    private static PaymentPolicy testPolicy() {
        var cfg = new PaymentPolicy();
        cfg.enabled = true;
        cfg.mode = "TEST";
        cfg.key = "fixture-only-encryption-material-for-test";
        cfg.keyId = "1";
        cfg.oldKey = "";
        cfg.batch = 100;
        cfg.days = List.of(1, 3, 7);
        cfg.suspend = 14;
        cfg.terms = "v1";
        cfg.lookback = 7;
        cfg.webhookAttempts = 5;
        return cfg;
    }

    @Test void reportsAllLocalStartupConflictsWithoutExposingSecrets() {
        var cfg = testPolicy();
        var env = new MockEnvironment().withProperty("app.billing-sandbox", "true")
            .withProperty("app.billing-demo", "true");
        for (String invalidKey : List.of("", "short-private-value")) {
            cfg.key = invalidKey;
            assertThatThrownBy(() -> cfg.validate(env)).isInstanceOf(IllegalStateException.class)
                .hasMessageContainingAll("PAYMENT_ENCRYPTION_KEY", "SPRING_PROFILES_ACTIVE",
                    "APP_BILLING_SANDBOX=false", "APP_BILLING_DEMO=false")
                .hasMessageNotContaining("short-private-value");
        }
    }

    @Test void localGatewayAcceptsTestOnlyAndRejectsMixedProductionProfiles() {
        var cfg = testPolicy();
        var env = new MockEnvironment();
        env.setActiveProfiles("local");
        cfg.validate(env);
        env.setActiveProfiles("local", "prod");
        assertThatThrownBy(() -> cfg.validate(env)).hasMessageContaining("TEST requires");
        cfg.mode = "LIVE";
        cfg.live = true;
        assertThatThrownBy(() -> cfg.validate(env)).hasMessageContaining("LIVE excludes");
    }

    @Test void exactMoneyAndProration() {
        assertThat(PaymentGateway.minor(new BigDecimal("123.45"),"ZAR")).isEqualTo(12345);
        assertThatThrownBy(()->PaymentGateway.minor(new BigDecimal("0.001"),"ZAR")).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->PaymentGateway.minor(BigDecimal.ONE,"JPY")).isInstanceOf(ApiException.class);
        var start=OffsetDateTime.parse("2028-02-01T12:00Z");
        assertThat(SubscriptionService.prorate(new BigDecimal("100.00"),start,start.plusDays(30),start.plusDays(15))).isEqualByComparingTo("50");
    }
    @Test void calendarKeepsLocalDayThroughShortMonthsAndLeapYears() {
        var zone=ZoneId.of("Africa/Johannesburg");
        for(int anchor:List.of(29,30,31)) {
            var start=OffsetDateTime.of(2028,1,anchor,9,15,0,0,ZoneOffset.UTC);
            var feb=SubscriptionService.boundary(start,"MONTHLY",zone,anchor);
            assertThat(feb.getDayOfMonth()).isEqualTo(29);
            assertThat(SubscriptionService.boundary(feb,"MONTHLY",zone,anchor)).isEqualTo(start.plusMonths(2));
        }
        var leap=OffsetDateTime.parse("2028-02-29T09:15Z");
        var annual=leap;
        for(int i=0;i<4;i++) annual=SubscriptionService.boundary(annual,"ANNUAL",zone,29);
        assertThat(annual).isEqualTo(leap.plusYears(4));
        var dst=SubscriptionService.boundary(OffsetDateTime.parse("2026-03-01T15:00Z"),"MONTHLY",ZoneId.of("America/New_York"),1);
        assertThat(dst.getHour()).isEqualTo(14);
    }
    @Test void retryOnlyConclusiveTemporaryFailures() {
        var cfg=new PaymentPolicy();
        cfg.days=List.of(1,3,7);cfg.retries=3;cfg.grace=-1;
        assertThat(cfg.graceDays(7)).isEqualTo(7);
        cfg.enabled=true;
        assertThat(cfg.graceDays(7)).isEqualTo(8);
        for(int i=1;i<=3;i++) assertThat(cfg.retryDay(i,PaystackGateway.classify("Insufficient funds"))).isEqualTo(cfg.days.get(i-1));
        assertThat(cfg.retryDay(4,"TEMPORARY")).isEqualTo(-1);
        for(String text:List.of("Authorization expired","authentication required","invalid card","do not honor","timeout","unknown"))
            assertThat(cfg.retryDay(1,PaystackGateway.classify(text))).isNegative();
    }
}
