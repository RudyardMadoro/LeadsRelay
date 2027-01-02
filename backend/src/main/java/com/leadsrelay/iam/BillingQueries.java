package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import java.io.IOException;
import java.util.*;
import org.springframework.http.*;
import org.springframework.stereotype.Service;

/** Callers resolve the tenant through workspace IAM or a fresh platform challenge before requesting private data. */
@Service
class BillingQueries {
    private final BillingStore b;
    private final EntitlementService access;
    private final SubscriptionService subscriptions;
    private final PaymentService payments;
    private final PlatformEvents audit;
    private final PaymentMethods methods;
    BillingQueries(BillingStore b,EntitlementService access,SubscriptionService subscriptions,PaymentService payments,PlatformEvents audit,PaymentMethods methods) {
        this.methods=methods;
        this.b=b; this.access=access; this.subscriptions=subscriptions; this.payments=payments; this.audit=audit;
    }

    Map<String,Object> details(UUID wid,boolean operator) {
        var result=new LinkedHashMap<String,Object>();
        var s=b.contract(wid,false);
        var cfg=b.settings();
        var terms=access.effective(wid,null);
        result.put("subscription",s);
        if(!operator) result.put("intent",PublicPricing.intent(b,wid));
        if(s.hasNonNull("next_plan")) result.put("next",b.one("select * from plan_version where id=?",id(s,"next_plan")));
        result.put("plans",b.rows("select * from current_offer where ? or (terms->>'visible')::boolean order by (terms->>'rank')::int",operator));
        result.put("profile",subscriptions.profile(wid));
        result.put("features",terms);
        result.put("usage",access.capacity(wid,terms));
        result.put("invoices",b.rows("""
            select i.*,coalesce((select sum(refunded) from billing_payment where invoice_id=i.id),0) refunded
            from invoice i where workspace_id=? order by issued desc
            """,wid));
        result.put("payments",b.rows(PaymentService.PAYMENTS+" where p.workspace_id=? order by submitted desc",wid));
        result.put("adjustments",b.rows("""
            select a.id,a.invoice_id,a.kind,a.amount,a.occurred_at from billing_adjustment a
            join invoice i on i.id=a.invoice_id where i.workspace_id=? order by occurred_at desc
            """,wid));
        result.put("notifications",b.rows("select created_at,message from notification where workspace_id=? and kind='BILLING' order by created_at desc limit 30",wid));
        result.put("blocked",b.rows("""
            select id,provider,billing_blocked_at,failure_reason,state from webhook_item
            where workspace_id=? and billing_blocked_at is not null and not billing_expired order by billing_blocked_at limit 100
            """,wid));
        result.put("sandbox",payments.sandbox());
        result.put("gateway",methods.overview(wid));
        var price=s.hasNonNull("next_price")?s.get("next_price").decimalValue():s.get("price").decimalValue();
        result.put("nextAmount",s.path("cancel_at_end").asBoolean()?java.math.BigDecimal.ZERO:
            price.add(money(price.multiply(cfg.path("tax").decimalValue()).movePointLeft(2))));
        result.put("contact",cfg.path("contact").asText().isBlank()?b.db.queryForObject("select support from platform_policy",String.class):cfg.path("contact").asText());
        for(var key:List.of("instructions","currencies","methods")) result.put(key,cfg.path(key));
        if(operator) {
            result.put("history",b.rows("select * from subscription_history where workspace_id=? order by id desc",wid));
            result.put("overrides",b.rows("select * from entitlement_override where workspace_id=? order by id desc",wid));
        }
        return result;
    }


    ResponseEntity<byte[]> invoiceFile(UUID wid,UUID iid) throws IOException {
        var i=payments.invoice(wid,iid);
        return download(InvoicePdf.render(i,b.rows(PaymentService.PAYMENTS+" where p.workspace_id=? and p.invoice_id=? and p.status='APPROVED'",wid,iid),
            b.rows("select * from billing_adjustment where invoice_id=?",iid)),"application/pdf",i.get("number").asText()+".pdf");
    }

    ResponseEntity<byte[]> proof(UUID wid,UUID pid,UUID actor) {
        var file=b.db.query("""
            select evidence,mime from billing_payment where workspace_id=? and id=? and evidence is not null
            """,(r,n)->download(r.getBytes(1),r.getString(2),"proof."+r.getString(2).split("/")[1]),wid,pid)
            .stream().findFirst().orElseThrow(()->new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Proof unavailable."));
        audit.record(actor,wid,pid,"PAYMENT_PROOF_VIEWED",null,null,"Review");
        return file;
    }
    ResponseEntity<byte[]> receipt(UUID wid,UUID pid) throws IOException {
        var data=b.one("""
            select r.snapshot from payment_receipt r join billing_payment p on p.id=r.payment_id where p.workspace_id=? and p.id=?
            """,wid,pid).get("snapshot");
        return download(InvoicePdf.receipt(data),"application/pdf","Receipt-"+data.path("reference").asText()+".pdf");
    }
    private ResponseEntity<byte[]> download(byte[] data,String mime,String name) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType(mime))
            .header("X-Content-Type-Options","nosniff").header("Content-Disposition","attachment; filename=\""+name+"\"").body(data);
    }

}
