package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import static com.leadsrelay.iam.PaymentGateway.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class PaymentCollections {
    private final BillingStore b;
    private final PaymentGatewayRegistry registry;
    private final PaymentPolicy cfg;
    private final PaymentService payments;
    private final PaymentMethods methods;
    private final PaymentVerification verification;
    private final TransactionTemplate tx;
    private final PlatformEvents audit;

    PaymentCollections(BillingStore b,PaymentGatewayRegistry registry,PaymentService payments,PaymentMethods methods,
                       PaymentVerification verification,TransactionTemplate tx,PlatformEvents audit) {
        this.b=b; this.registry=registry; cfg=registry.policy; this.payments=payments; this.methods=methods;
        this.verification=verification; this.tx=tx; this.audit=audit;
    }
    record Checkout(UUID id,String reference,String url,String status) {}
    private record Claim(UUID id,Order order,String authorization) {
        @Override public String toString() { return id.toString(); }
    }

    Checkout start(UUID wid,UUID actor,UUID invoice,UUID key,boolean consent,String terms) {
        var gateway=registry.get(Capability.HOSTED);
        validate(consent && cfg.terms.equals(terms) && key!=null,"Accept the current recurring terms.");
        var claim=tx.execute(status->{
            var s=b.contract(wid,true);
            var existing=b.rows("""
                select p.id,p.invoice_id,p.submitted_by,a.terms_version from payment_attempt a join billing_payment p on p.id=a.payment_id
                where a.workspace_id=? and a.request_key=?
                """,wid,key);
            if(!existing.isEmpty()) {
                var old=existing.getFirst();
                if(!Objects.equals(Objects.toString(invoice,null),old.path("invoice_id").asText(null))
                    || !actor.toString().equals(old.path("submitted_by").asText()) || !terms.equals(old.path("terms_version").asText()))
                    throw conflict("Payment key already used.");
                return new Claim(id(old,"id"),null,null);
            }
            validate(!s.path("cancel_at_end").asBoolean(),"Reverse the scheduled cancellation before enrolling.");
            var i=invoice==null?null:payments.invoice(wid,invoice);
            if(i!=null && (!Set.of("OPEN","PARTIALLY_PAID","OVERDUE").contains(i.path("status").asText()) ||
                pending(invoice))) throw conflict("This invoice is settled, closed or awaiting confirmation.");
            if(i==null && b.db.queryForObject("select exists(select from billing_payment where workspace_id=? and purpose='SETUP' and status='PENDING')",
                Boolean.class,wid)) throw conflict("A card setup is already in progress.");
            return reserve(gateway,wid,actor,i,key,null,1,b.now());
        });
        if(claim.order()!=null) {
            try {
                String url=gateway.initialize(claim.order());
                b.db.update("update payment_attempt set state='INITIALIZED',checkout_url=? where payment_id=? and state='PROCESSING'",url,claim.id());
            } catch(Failure e) { verification.unknown(wid,claim.id(),e.getMessage()); }
        }
        var p=b.one("select p.reference,p.status,a.checkout_url from billing_payment p join payment_attempt a on a.payment_id=p.id where p.id=?",claim.id());
        return new Checkout(claim.id(),p.get("reference").asText(),p.path("checkout_url").asText(null),p.get("status").asText());
    }
    private boolean pending(UUID invoice) {
        return b.db.queryForObject("select exists(select from billing_payment where invoice_id=? and status='PENDING')",Boolean.class,invoice);
    }
    Checkout resume(UUID wid,UUID actor,UUID pid) {
        registry.get(Capability.HOSTED);
        var p=b.one("""
            select p.reference,a.checkout_url from billing_payment p join payment_attempt a on a.payment_id=p.id
            where p.workspace_id=? and p.submitted_by=? and p.id=? and p.status='PENDING' and p.provider=? and p.environment=?
            and a.checkout_url is not null and a.kind in ('CHECKOUT','SETUP')
            """,wid,actor,pid,cfg.provider,cfg.mode);
        return new Checkout(pid,p.get("reference").asText(),p.get("checkout_url").asText(),"PENDING");
    }
    private Claim reserve(PaymentGateway gateway,UUID wid,UUID actor,JsonNode invoice,UUID key,JsonNode method,int number,OffsetDateTime scheduled) {
        boolean setup=invoice==null;
        var amount=setup?gateway.minimum():invoice.get("balance").decimalValue();
        String currency=setup?gateway.currency():invoice.get("currency").asText();
        validate(currency.equals(gateway.currency()) && amount.compareTo(gateway.minimum())>=0,"Unsupported currency or below the minimum card amount.");
        String email=method==null?b.db.queryForObject("select email from app_user where id=?",String.class,actor):method.get("email").asText();
        validate(email!=null && !email.isBlank(),"A verified account email is required.");
        String ref="LR-"+UUID.randomUUID();
        var now=b.now();
        String kind=setup?"SETUP":method==null?"CHECKOUT":number==1?"RENEWAL":"RETRY";
        UUID pid=b.db.queryForObject("""
            insert into billing_payment(workspace_id,invoice_id,provider,method,reference,amount,currency,payment_date,status,
             submitted,submitted_by,environment,purpose) values(?,?,?,?,?,?,?,?,'PENDING',?,?,?,?) returning id
            """,UUID.class,wid,setup?null:id(invoice,"id"),cfg.provider,method==null?"Hosted card":"Card •••• "+method.get("last_four").asText(),
            ref,amount,currency,now.toLocalDate(),now,actor,cfg.mode,setup?"SETUP":"INVOICE");
        b.db.update("""
            insert into payment_attempt(payment_id,workspace_id,provider,environment,request_key,method_id,email,consent_revision,terms_version,
              kind,number,scheduled_at,attempted_at,state,verify_after) values(?,?,?,?,?,?,?,?,?,?,?,?,?,'PROCESSING',?)
            """,pid,wid,cfg.provider,cfg.mode,key,method==null?null:id(method,"id"),email,methods.revision(wid),cfg.terms,kind,number,
            scheduled,now,now.plusMinutes(2));
        audit.record(actor,wid,pid,"PAYMENT_"+kind,null,"PROCESSING",cfg.mode);
        return new Claim(pid,new Order(ref,email,amount,currency),method==null?null:methods.code(method));
    }

    List<UUID> due() {
        if(!cfg.enabled || !cfg.collections) return List.of();
        var gateway=registry.get(Capability.REUSABLE_CARD);
        return b.db.queryForList("""
            select i.workspace_id from invoice i join subscription s using(workspace_id) join workspace w on w.id=i.workspace_id
            join payment_consent c on c.workspace_id=i.workspace_id and c.enabled
            join payment_method m on m.workspace_id=i.workspace_id and m.is_default and m.environment=c.environment and m.provider=c.provider
            left join lateral (select a.next_retry from payment_attempt a join billing_payment p on p.id=a.payment_id
              where p.invoice_id=i.id and a.method_id is not null order by a.number desc limit 1) last_attempt on true
            where i.status in ('OPEN','OVERDUE','PARTIALLY_PAID') and i.collect_automatically and i.due<=? and i.due>?
            and not s.held and not s.cancel_at_end and w.lifecycle='ACTIVE' and s.status not in ('CANCELLED','SUSPENDED')
            and c.provider=? and c.environment=? and c.terms_version=? and m.expiry>=? and i.currency=? and i.balance>=?
            and (last_attempt.next_retry<=? or not exists(select from payment_attempt a join billing_payment p on p.id=a.payment_id
                where p.invoice_id=i.id and a.method_id is not null))
            and not exists(select from billing_payment where invoice_id=i.id and status='PENDING')
            order by i.due limit ?
            """,UUID.class,b.now(),b.now().minusDays(cfg.suspend),cfg.provider,cfg.mode,cfg.terms,b.now().toLocalDate(),
            gateway.currency(),gateway.minimum(),b.now(),cfg.batch);
    }
    void collect(UUID wid) {
        if(!cfg.enabled || !cfg.collections) return;
        var gateway=registry.get(Capability.REUSABLE_CARD);
        var claim=tx.execute(status->{
            if(b.db.queryForList("select workspace_id from subscription where workspace_id=? for update skip locked",wid).isEmpty()) return null;
            var s=b.contract(wid,false);
            if(s.path("held").asBoolean() || s.path("cancel_at_end").asBoolean() ||
                Set.of("CANCELLED","SUSPENDED").contains(s.path("status").asText()) || !methods.consented(wid)
                || !b.db.queryForObject("select lifecycle='ACTIVE' from workspace where id=?",Boolean.class,wid)) return null;
            var invoices=b.rows("""
                select * from invoice where workspace_id=? and status in ('OPEN','OVERDUE','PARTIALLY_PAID') and collect_automatically
                and due<=? and due>? and currency=? and balance>=?
                """,wid,b.now(),b.now().minusDays(cfg.suspend),gateway.currency(),gateway.minimum());
            var method=methods.current(wid);
            if(invoices.isEmpty() || method==null) return null;
            var i=invoices.getFirst();
            UUID iid=id(i,"id");
            if(pending(iid)) return null;
            var previous=b.rows("""
                select a.* from payment_attempt a join billing_payment p on p.id=a.payment_id where p.invoice_id=? and a.method_id is not null
                order by a.number desc limit 1
                """,iid);
            int number=1;
            var scheduled=time(i,"due");
            if(!previous.isEmpty()) {
                var last=previous.getFirst();
                if(!last.hasNonNull("next_retry") || time(last,"next_retry").isAfter(b.now()) ||
                    last.get("number").asInt()>cfg.retries) return null;
                number=last.get("number").asInt()+1;
                scheduled=time(last,"next_retry");
                b.db.update("update payment_attempt set next_retry=null where payment_id=?",id(last,"payment_id"));
            }
            return reserve(gateway,wid,null,i,UUID.randomUUID(),method,number,scheduled);
        });
        if(claim==null) return;
        try { gateway.charge(claim.order(),claim.authorization()); }
        catch(Failure error) { verification.unknown(wid,claim.id(),error.getMessage()); }
        verification.verify(wid,claim.id());
    }
}
