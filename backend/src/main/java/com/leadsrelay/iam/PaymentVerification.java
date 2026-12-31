package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import static com.leadsrelay.iam.PaymentGateway.*;
import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class PaymentVerification {
    private final BillingStore b;
    private final PaymentGatewayRegistry registry;
    private final PaymentPolicy cfg;
    private final PaymentService payments;
    private final PaymentMethods methods;
    private final PaymentReview review;
    private final TransactionTemplate tx;
    private final PlatformEvents audit;
    private final MeterRegistry metrics;

    PaymentVerification(BillingStore b,PaymentGatewayRegistry registry,PaymentService payments,PaymentMethods methods,
                        PaymentReview review,TransactionTemplate tx,PlatformEvents audit,MeterRegistry metrics) {
        this.b=b; this.registry=registry; cfg=registry.policy; this.payments=payments; this.methods=methods;
        this.review=review; this.tx=tx; this.audit=audit; this.metrics=metrics;
    }
    JsonNode verify(UUID wid,UUID pid) {
        var p=payments.payment(wid,pid);
        var gateway=registry.get(p.path("provider").asText(),Capability.HOSTED);
        validate(cfg.mode.equals(p.path("environment").asText()),"Payment environment unavailable.");
        Result result;
        try { result=gateway.verify(p.get("reference").asText()); }
        catch(Failure e) {
            unknown(wid,pid,e.getMessage());
            return payments.payment(wid,pid);
        }
        tx.executeWithoutResult(status->apply(wid,pid,result));
        return payments.payment(wid,pid);
    }
    void unknown(UUID wid,UUID pid,String reason) {
        tx.executeWithoutResult(status->{
            b.contract(wid,true);
            var p=payments.payment(wid,pid);
            if(p.path("status").asText().equals("PENDING")) {
                pending(pid,"UNKNOWN",reason);
                audit.failure("payment_unknown");
            }
            review.record(p.get("reference").asText(),reason);
        });
    }
    private void pending(UUID pid,String state,String reason) {
        b.db.update("update payment_attempt set state=?,failure=?,last_checked=?,verify_after=? where payment_id=?",
            state,reason,b.now(),b.now().plusMinutes(5),pid);
    }
    private String mismatch(JsonNode p,JsonNode a,Result result) {
        if(!cfg.mode.equals(result.environment())) return "ENVIRONMENT_MISMATCH";
        if(!p.get("reference").asText().equals(result.reference())) return "REFERENCE_MISMATCH";
        if(!p.get("currency").asText().equals(result.currency())) return "CURRENCY_MISMATCH";
        if(minor(p.get("amount").decimalValue(),result.currency())!=result.minor()) return "AMOUNT_MISMATCH";
        if(!a.get("email").asText().equalsIgnoreCase(result.email()) || a.hasNonNull("method_id") &&
            !Objects.equals(a.path("customer").asText(),result.customer())) return "CUSTOMER_MISMATCH";
        if(result.id().isBlank() || p.hasNonNull("gateway_id") && !result.id().equals(p.get("gateway_id").asText())) return "ID_MISMATCH";
        if(result.outcome()==Outcome.SUCCESS && (result.paidAt()==null || result.customer().isBlank())) return "INCOMPLETE_EVIDENCE";
        if(b.db.queryForObject("select exists(select from billing_payment where provider=? and environment=? and gateway_id=? and id<>?)",
            Boolean.class,cfg.provider,cfg.mode,result.id(),id(p,"id"))) return "DUPLICATE";
        return null;
    }
    private void apply(UUID wid,UUID pid,Result result) {
        var s=b.contract(wid,true);
        var p=b.one("select * from billing_payment where workspace_id=? and id=?",wid,pid);
        var a=b.one("""
            select a.*,m.customer from payment_attempt a left join payment_method m on m.id=a.method_id
            where a.payment_id=? and a.workspace_id=?
            """,pid,wid);
        String ref=p.get("reference").asText();
        boolean open=p.path("status").asText().equals("PENDING");
        String reason=mismatch(p,a,result);
        if(reason==null && result.outcome()==Outcome.REVERSED) reason="REVERSED";
        if(reason!=null) {
            if(open) pending(pid,"UNKNOWN",reason);
            review.record(ref,reason);
            return;
        }
        if(!open) {
            boolean approved=p.get("status").asText().equals("APPROVED");
            if(approved!=(result.outcome()==Outcome.SUCCESS)) review.record(ref,approved?"MISSING_PROVIDER":"UNALLOCATED");
            else review.record(ref,"MATCHED");
            return;
        }
        if(result.outcome()==Outcome.PENDING) {
            pending(pid,"PENDING",null);
            if(time(p,"submitted").plusHours(1).isBefore(b.now())) review.record(ref,"STUCK_PENDING");
            return;
        }
        boolean success=result.outcome()==Outcome.SUCCESS;
        UUID actor=p.hasNonNull("submitted_by")?id(p,"submitted_by"):null;
        String state=success?"APPROVED":result.outcome().name();
        if(success && p.hasNonNull("invoice_id")) {
            var i=payments.invoice(wid,id(p,"invoice_id"));
            if(!Set.of("OPEN","PARTIALLY_PAID","OVERDUE").contains(i.path("status").asText())
                || i.get("balance").decimalValue().compareTo(p.get("amount").decimalValue())!=0
                || s.path("cancel_at_end").asBoolean() || s.path("status").asText().equals("CANCELLED")
                || s.hasNonNull("cancelled_at") && !time(s,"cancelled_at").isBefore(time(p,"submitted"))) {
                pending(pid,"UNKNOWN","UNALLOCATED");
                review.record(ref,"UNALLOCATED");
                return;
            }
            payments.allocate(wid,actor,p);
        }
        OffsetDateTime retry=null;
        if(success) {
            methods.save(wid,actor,a,result);
            if(s.hasNonNull("grace_end") && !s.path("held").asBoolean() && p.hasNonNull("invoice_id"))
                b.notify(wid,"restored:"+pid,"Subscription payment received. Billing restrictions have ended.");
        } else if(a.hasNonNull("method_id") && methods.consented(wid) && state.equals("FAILED")) {
            int day=cfg.retryDay(a.path("number").asInt(),result.failure());
            if(day>0) {
                var due=time(payments.invoice(wid,id(p,"invoice_id")),"due");
                var target=due.plusDays(day);
                retry=target.isAfter(b.now().plusDays(1))?target:b.now().plusDays(1);
                if(!retry.isBefore(due.plusDays(cfg.suspend))) retry=null;
                if(retry!=null) b.notify(wid,"retry:"+pid,"Payment retry scheduled for "+retry.toLocalDate()+" UTC. Review your default card.");
            }
        }
        var paid=success?result.paidAt().withOffsetSameInstant(ZoneOffset.UTC):null;
        b.db.update("""
            update billing_payment set status=?,settled=?,gateway_id=?,verified_at=?,fee=?,payment_date=coalesce(?,payment_date) where id=?
            """,state,paid,result.id(),b.now(),result.fee(),paid==null?null:paid.toLocalDate(),pid);
        b.db.update("""
            update payment_attempt set state=?,failure=?,last_checked=?,next_retry=?,verify_after=null,checkout_url=null where payment_id=?
            """,state,success?null:result.failure(),b.now(),retry,pid);
        b.db.update("insert into payment_event values(?,?,?,?,?)",cfg.provider,ref,pid,state,b.now());
        if(success) b.db.update("""
            insert into payment_receipt select p.id,?,jsonb_build_object('reference',p.reference,'amount',p.amount,
            'currency',p.currency,'paid',p.settled,'method',p.method,'invoice',coalesce(i.number,'Card setup'),
            'business',w.name,'environment',p.environment) from billing_payment p join workspace w on w.id=p.workspace_id
            left join invoice i on i.id=p.invoice_id where p.id=?
            """,b.now(),pid);
        audit.record(actor,wid,pid,"PAYMENT_VERIFIED","PENDING",state,cfg.provider);
        b.notify(wid,"payment:"+pid,success?"Payment confirmed. Download your receipt in Payments.":
            state.equals("CANCELLED")?"Checkout cancelled. Review your outstanding balance.":"Payment failed. Review your card or pay the invoice in Billing.");
        metrics.counter("leadsrelay.payment.outcomes","status",state).increment();
        review.record(ref,"MATCHED");
    }
}
