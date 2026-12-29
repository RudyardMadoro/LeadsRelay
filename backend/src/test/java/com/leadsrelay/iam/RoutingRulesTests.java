package com.leadsrelay.iam;

import static com.leadsrelay.iam.RoutingRules.*;
import static org.assertj.core.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class RoutingRulesTests {
    private Condition when(Operator operator,String... values) {
        return new Condition("budget",operator,List.of(values));
    }

    @Test void missingAndMalformedInputsNeverSatisfyNegativeComparisons() {
        Value badNumber=new Value(Type.NUMBER,List.of("N/A"));
        for (Operator operator:Operator.values()) {
            var c=when(operator,"10","20");
            assertThat(c.matches(null)).isEqualTo(operator==Operator.EMPTY);
            assertThat(c.matches(badNumber)).isFalse();
        }
    }

    @Test void typedNumbersAndDatesUseInclusiveBoundsAndValidateOperands() {
        var amount=new Value(Type.NUMBER,List.of("50000.00"));
        assertThat(when(Operator.EQUALS,"50000").matches(amount)).isTrue();
        assertThat(when(Operator.GT,"9000").matches(amount)).isTrue();
        assertThat(when(Operator.LT,"99999").matches(amount)).isTrue();
        assertThat(when(Operator.BETWEEN,"10000","50000").matches(amount)).isTrue();
        assertThat(when(Operator.LT,"2027-01-02").matches(new Value(Type.DATE,List.of("2027-01-01")))).isTrue();
        Map<String,Field> fields=Map.of("budget",new Field("budget","Budget",Type.NUMBER,List.of()));
        assertThatThrownBy(()->when(Operator.BETWEEN,"9","7").validate(fields)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->when(Operator.GT,"malformed").validate(fields)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->when(Operator.CONTAINS,"7").validate(fields)).isInstanceOf(ApiException.class);
    }

    @Test void textIsCaseInsensitiveAndMultiselectUsesMembership() {
        var city=new Value(Type.TEXT,List.of("Harare"));
        assertThat(when(Operator.CONTAINS,"ARA").matches(city)).isTrue();
        assertThat(when(Operator.STARTS_WITH,"har").matches(city)).isTrue();
        assertThat(when(Operator.NOT_EQUALS,"Lusaka").matches(city)).isTrue();
        var topics=new Value(Type.MULTI_SELECT,List.of("Cloud","Analytics"));
        assertThat(when(Operator.IN,"Software","Analytics").matches(topics)).isTrue();
        assertThat(when(Operator.NOT_IN,"Software").matches(topics)).isTrue();
        assertThat(when(Operator.CONTAINS,"Cloud").matches(topics)).isTrue();
        assertThat(when(Operator.CONTAINS,"Cl").matches(topics)).isFalse();
        assertThat(when(Operator.NOT_EMPTY).matches(new Value(Type.BOOLEAN,List.of("false")))).isTrue();
    }
}
