package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;

class RecipientPhoneTests {
    @Test void normalizesInternationalAndLocalNumbersWithExplicitCountryPrecedence() {
        assertThat(RecipientPhone.resolve("0641727623","South Africa","ZW","DE").normalizedPhone()).isEqualTo("+27641727623");
        assertThat(RecipientPhone.resolve("0771234567",null,"ZW","ZA").normalizedPhone()).isEqualTo("+263771234567");
        assertThat(RecipientPhone.resolve("0771 234 567",null,null,"ZW").participant()).isEqualTo("263771234567");
        assertThat(RecipientPhone.resolve("064 172 7623","+27",null,null).normalizedPhone()).isEqualTo("+27641727623");
        assertThat(RecipientPhone.resolve("0027-64-172-7623",null,null,null).normalizedPhone()).isEqualTo("+27641727623");
        assertThat(RecipientPhone.resolve("+27 (64) 172-7623","ZW",null,null).participant()).isEqualTo("27641727623");
    }

    @Test void noGlobalRegionAndNoInventedDigits() {
        assertThat(RecipientPhone.resolve("0641727623",null,null,null).error()).contains("country");
        assertThat(RecipientPhone.resolve(null,"ZW",null,null).error()).contains("Add");
        for (String invalid : new String[]{"1234","+27invalid","0641727623 ext. 2","++27641727623",""}) {
            var phone=RecipientPhone.resolve(invalid,"ZA",null,null);
            assertThat(phone.normalizedPhone()).isNull();
            assertThatThrownBy(phone::participant).isInstanceOf(ApiException.class);
        }
    }
}
