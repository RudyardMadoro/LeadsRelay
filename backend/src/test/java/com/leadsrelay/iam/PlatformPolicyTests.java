package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;

class PlatformPolicyTests {
    @Test void transitionsAreExplicit() {
        assertThat(PlatformController.transition("ACTIVE","SUSPEND")).isEqualTo("SUSPENDED");
        assertThat(PlatformController.transition("ACTIVE","DEACTIVATE")).isEqualTo("DEACTIVATED");
        assertThat(PlatformController.transition("SUSPENDED","REACTIVATE")).isEqualTo("ACTIVE");
        assertThat(PlatformController.transition("PENDING_APPROVAL","APPROVE")).isEqualTo("ACTIVE");
        assertThatThrownBy(()->PlatformController.transition("SUSPENDED","APPROVE")).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->PlatformController.transition("ONBOARDING","REACTIVATE")).isInstanceOf(ApiException.class);
    }
    @Test void regionalSettingsRequireIanaAndCurrency() {
        OnboardingController.region("Africa/Harare","USD");
        assertThatThrownBy(()->OnboardingController.region("Local","ZAR")).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->OnboardingController.region("UTC","123")).isInstanceOf(ApiException.class);
    }
    @Test void authenticatorInteroperability() {
        assertThat(PlatformSecurity.code("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",1)).isEqualTo("287082");
    }
}
