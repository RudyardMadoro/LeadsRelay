package com.leadsrelay.iam;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpHeaders;

interface PaymentGateway {
    enum Capability { HOSTED, REUSABLE_CARD, REFUND, TRANSACTION_LIST, WEBHOOK }
    enum Outcome { SUCCESS, FAILED, CANCELLED, PENDING, REVERSED }
    record Order(String reference,String email,BigDecimal amount,String currency) {}
    record Card(String code,String signature,String brand,String lastFour,YearMonth expiry) {
        @Override public String toString() { return "[protected]"; }
    }
    record Result(String id,String reference,String environment,String currency,long minor,String email,String customer,
                  Outcome outcome,String failure,BigDecimal fee,Card card,OffsetDateTime paidAt) {}
    record Event(String key,String type,String reference,String resource) {}
    record Refund(String id,String reference,String transaction,String environment,String currency,long minor,String status) {}
    record Page(List<Result> entries,List<Refund> refunds,boolean more) {}

    String name();
    Set<Capability> capabilities();
    String currency();
    BigDecimal minimum();
    String initialize(Order order);
    void charge(Order order,String code);
    Result verify(String reference);
    Page list(Instant since,Instant until,int page,int size);
    String refund(String transaction,String key,BigDecimal amount,String currency);
    Refund lookupRefund(String id,String key);
    Event authenticate(byte[] body,HttpHeaders headers);

    static long minor(BigDecimal amount,String currency) {
        int scale=Currency.getInstance(currency).getDefaultFractionDigits();
        BillingStore.validate(scale==2 && amount.signum()>0 && amount.scale()<=scale,"Invalid payment amount or currency.");
        return amount.movePointRight(scale).longValueExact();
    }
    class Failure extends RuntimeException {
        Failure(String category) { super(category); }
    }
}
