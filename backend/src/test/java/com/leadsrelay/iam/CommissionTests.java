package com.leadsrelay.iam;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.leadsrelay.iam.CommissionPlan.*;

class CommissionTests {
    private final UUID a=UUID.randomUUID(),b=UUID.randomUUID();
    private CommissionPlan model(String method){
        return new CommissionPlan(null,0,"Regional",null,true,LocalDate.now(),null,"USD",method,"OWNER","MONTH",true,"REVERSE",
            null,null,null,null,new BigDecimal("5"),List.of(new ServiceRate(a,true,new BigDecimal("12.5")),new ServiceRate(b,false,BigDecimal.TEN)),
            List.of(new Tier(1,new BigDecimal("100")),new Tier(11,new BigDecimal("150"))));
    }
    @Test void progressiveAndServiceModels() {
        var tiered=model("TIERED");
        tiered.validate();
        BigDecimal total=BigDecimal.ZERO;
        for(int n=1;n<=15;n++)total=total.add(tiered.total(tiered.price(a,n),Closing.empty()));
        assertThat(total).isEqualByComparingTo("1750");
        var service=model("SERVICE");
        service.validate();
        assertThat(service.total(service.price(b,1),Closing.empty())).isEqualByComparingTo("10");
        var sale=new Closing(new BigDecimal("100.04"),"USD",null,null,null,null,null);
        assertThat(service.total(service.price(a,1),sale)).isEqualByComparingTo("12.51");
        var percent=model("PERCENT");
        assertThat(percent.total(percent.price(a,1),sale)).isEqualByComparingTo("5.00");
        assertThatThrownBy(()->percent.total(percent.price(a,1),Closing.empty())).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->money(new BigDecimal("1.01"),"JPY")).isInstanceOf(ApiException.class);
        assertThat(money(new BigDecimal("1.001"),"KWD")).isEqualByComparingTo("1.001");
    }
    @Test void centsAreConservedAndInvalidSplitsFail(){
        var half=BigDecimal.valueOf(50);
        var total=new BigDecimal("7.01");
        var shares=List.of(new Share(a,half),new Share(b,half));
        assertThat(split(shares,total)).isEqualTo(split(shares.reversed(),total));
        assertThat(split(shares,total).values().stream().reduce(BigDecimal.ZERO,BigDecimal::add)).isEqualByComparingTo(total);
        assertThatThrownBy(()->split(List.of(shares.getFirst()),total)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->split(List.of(shares.getFirst(),shares.getFirst()),total)).isInstanceOf(ApiException.class);
    }
}
