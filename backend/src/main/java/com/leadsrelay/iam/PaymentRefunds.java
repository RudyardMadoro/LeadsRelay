package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import static com.leadsrelay.iam.PaymentGateway.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class PaymentRefunds {
    private final BillingStore b;
    private final PaymentGatewayRegistry registry;
    private final PaymentPolicy cfg;
    private final PaymentReview review;
    private final TransactionTemplate tx;
    private final PlatformEvents events;

    PaymentRefunds(BillingStore b,PaymentGatewayRegistry registry,PaymentReview review,TransactionTemplate tx,PlatformEvents events) {
        this.b=b; this.registry=registry; cfg=registry.policy; this.review=review; this.tx=tx; this.events=events;
    }
    record Request(BigDecimal amount,String reason,boolean confirmed) {}
    private JsonNode row(UUID key) {
        return b.one("""
            select r.*,p.reference,p.invoice_id,p.currency,p.gateway_id from payment_refund r join billing_payment p on p.id=r.payment_id
            where r.id=? and r.provider=? and r.environment=?
            """,key,cfg.provider,cfg.mode);
    }
    JsonNode initiate(UUID actor,UUID pid,UUID key,Request input) {
        PlanCatalog.reason(input.reason);
        validate(key!=null && input.confirmed && input.amount!=null && input.amount.signum()>0 && input.amount.scale()<=2,
            "Confirm a positive two-decimal refund.");
        var gateway=registry.get(Capability.REFUND);
        validate(input.amount.precision()<=18,"Refund amount is too large.");
        boolean fresh=tx.execute(status->{
            var wid=id(b.one("select workspace_id from billing_payment where id=? and environment=? and provider=?",pid,cfg.mode,cfg.provider),"workspace_id");
            b.contract(wid,true);
            if(b.db.queryForObject("select exists(select from payment_refund where id=?)",Boolean.class,key)) {
                var old=row(key);
                if(!pid.equals(id(old,"payment_id")) || !actor.equals(id(old,"actor")) || !input.reason.equals(old.get("reason").asText())
                    || input.amount.compareTo(old.get("amount").decimalValue())!=0) throw conflict("Refund key already used.");
                return false;
            }
            int inserted=b.db.update("""
                insert into payment_refund(id,payment_id,workspace_id,provider,environment,amount,reason,actor,requested,status,check_after)
                select ?,id,workspace_id,provider,environment,?,?,?,?,'REQUESTED',? from billing_payment p
                where id=? and status='APPROVED' and settled>=? and amount-refunded>=?+
                  coalesce((select sum(amount) from payment_refund where payment_id=p.id and status in ('REQUESTED','PROCESSING')),0)
                and not exists(select from payment_comparison where reference=p.reference and resolved_at is null
                    and (finding='REVERSED' or finding like 'DISPUTE%'))
                and not exists(select from billing_adjustment where id=?)
                """,key,input.amount,input.reason,actor,b.now(),b.now().plusMinutes(2),pid,b.now().minusYears(1),input.amount,key);
            if(inserted!=1) throw conflict("Check settlement date, open disputes and unreserved refundable balance.");
            events.record(actor,wid,key,"REFUND_REQUESTED",null,input.amount.toPlainString(),input.reason);
            b.notify(wid,"refund:"+key,"A refund of "+input.amount.toPlainString()+" "+row(key).path("currency").asText()+" was requested.");
            return true;
        });
        if(fresh) {
            var r=row(key);
            try {
                String remote=gateway.refund(r.get("reference").asText(),key.toString(),input.amount,r.get("currency").asText());
                b.db.update("update payment_refund set remote_id=?,status='PROCESSING' where id=? and status='REQUESTED'",remote,key);
                check(key);
            } catch(Failure e) { review.record(key.toString(),"REFUND_"+e.getMessage()); }
        }
        return row(key);
    }
    void check(UUID key) {
        var r=row(key);
        String remote=r.path("remote_id").asText(null);
        Refund result;
        try { result=registry.get(Capability.REFUND).lookupRefund(remote,key.toString()); }
        catch(Failure e) { review.record(key.toString(),"REFUND_"+e.getMessage()); return; }
        if(!result.id().matches("[0-9]+") || remote!=null && !remote.equals(result.id()) ||
            !result.reference().isBlank() && !key.toString().equals(result.reference()) ||
            !cfg.mode.equals(result.environment()) || !r.get("gateway_id").asText().equals(result.transaction()) ||
            !r.get("currency").asText().equals(result.currency()) || minor(r.get("amount").decimalValue(),result.currency())!=result.minor()
            || result.status().equals("REVIEW")) {
            review.record(key.toString(),"REFUND_DISCREPANCY");
            return;
        }
        tx.executeWithoutResult(status->{
            UUID wid=id(r,"workspace_id"),actor=id(r,"actor"),pid=id(r,"payment_id");
            b.contract(wid,true);
            boolean done=!"PROCESSING".equals(result.status());
            if(b.db.update("""
                update payment_refund set remote_id=?,status=?,completed=?,check_after=? where id=? and status in ('REQUESTED','PROCESSING')
                """,result.id(),result.status(),done?b.now():null,done?null:b.now().plusMinutes(15),key)==0) {
                if(!row(key).path("status").asText().equals(result.status())) review.record(key.toString(),"REFUND_DISCREPANCY");
                return;
            }
            if("SUCCESSFUL".equals(result.status())) {
                var amount=r.get("amount").decimalValue();
                b.db.update("update billing_payment set refunded=refunded+? where id=?",amount,pid);
                if(r.hasNonNull("invoice_id")) b.db.update("insert into billing_adjustment values(?,?,?,'REFUND',?,?,?,?)",
                    key,id(r,"invoice_id"),pid,amount,r.get("reason").asText(),actor,b.now());
            }
            if(done) {
                events.record(actor,wid,key,"REFUND_CONFIRMED",null,result.status(),r.get("reason").asText());
                b.notify(wid,"refund-complete:"+key,"Refund "+result.status().toLowerCase(Locale.ROOT)+". Review your payment history.");
            }
        });
    }
}
